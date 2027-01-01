package com.zeqi.application.career;

import com.zeqi.application.scoring.service.JobNatureClassifier;
import com.zeqi.application.scoring.service.JobTrackService;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

import static com.zeqi.application.career.CareerModels.*;
import static com.zeqi.application.career.CareerStore.*;

@Service
public class CareerDossierService {
    private final CareerStore store;
    private final JobTrackService tracks;
    private static final Set<String> SECTIONS = Set.of("stageSummary","skillAssets","targetDirections","marketAnchor","actionRoadmap");

    public CareerDossierService(CareerStore store, JobTrackService tracks) {
        this.store = store;
        this.tracks = tracks;
    }

    private Dossier row(ResultSet r, int index) throws SQLException {
        var p = new Profile(r.getString("stage_summary"), store.decode(r.getString("skill_assets_json"), Skills.class),
                store.list(r.getString("target_directions_json"), Direction.class),
                store.list(r.getString("market_anchor_json"), Salary.class),
                store.decode(r.getString("action_roadmap_json"), Roadmap.class));
        return new Dossier(r.getLong("version_no"), p, store.list(r.getString("linked_track_ids_json"), Long.class),
                store.list(r.getString("locked_sections_json"), String.class), r.getString("change_summary"), r.getString("updated_at"));
    }

    Dossier current() {
        return store.db.query("SELECT * FROM user_career_dossier WHERE is_current=1", this::row).stream().findFirst().orElse(null);
    }

    List<Dossier> history() {
        return store.db.query("SELECT * FROM user_career_dossier WHERE is_current=0 ORDER BY version_no DESC", this::row);
    }

    public Dossier save(long rev, Profile input) {
        return store.write(rev, () -> {
            Dossier before = current();
            Profile p = normalize(input);
            if (before != null && p.equals(before.profile())) return before;
            return append(p, before == null ? List.of() : before.linkedTrackIds(),
                    before == null ? List.of() : before.lockedSections(), before == null ? "创建档案" : "编辑档案");
        });
    }

    private Profile normalize(Profile p) {
        if (p == null) throw new IllegalArgumentException("请填写职业档案");
        Skills s = p.skillAssets() == null ? new Skills("", "") : p.skillAssets();
        Roadmap r = p.actionRoadmap() == null ? new Roadmap("", "") : p.actionRoadmap();
        List<Direction> goals = new ArrayList<>();
        Set<String> names = new HashSet<>();
        if (p.targetDirections() != null) for (var d : p.targetDirections()) {
            if (d == null || d.priority() == null || !Set.of("PRIMARY", "BACKUP", "LATER").contains(d.priority()))
                throw new IllegalArgumentException("请选择方向优先级");
            String name = required(d.name(), 36);
            if (!names.add(name)) throw new IllegalArgumentException("求职方向名称重复");
            var natures = d.preferredJobNatures() == null ? List.<String>of() : d.preferredJobNatures();
            if (natures.stream().anyMatch(n -> n == null || !JobNatureClassifier.CANONICAL_NATURES.contains(n)))
                throw new IllegalArgumentException("请选择有效的求职性质");
            goals.add(new Direction(name, JobNatureClassifier.normalizeNatures(natures), d.priority()));
        }
        List<Salary> salaries = new ArrayList<>();
        Set<String> units = new HashSet<>();
        if (p.marketAnchor() != null) for (var a : p.marketAnchor()) {
            if (a == null || a.unit() == null || !Set.of("MONTHLY_K","DAILY_CNY").contains(a.unit()) || !units.add(a.unit()))
                throw new IllegalArgumentException("请分别填写月薪和日薪");
            if (a.min() == null && a.max() == null) continue;
            if ((a.min() != null && a.min() <= 0) || (a.max() != null && a.max() <= 0)
                    || (a.min() != null && a.max() != null && a.min() > a.max()))
                throw new IllegalArgumentException("请核对薪资范围，上限不能低于下限");
            salaries.add(a);
        }
        var profile = new Profile(clean(p.stageSummary(), 800), new Skills(clean(s.strengths(), 1200), clean(s.gaps(), 1200)),
                goals, salaries, new Roadmap(clean(r.nearTerm(), 1200), clean(r.longTerm(), 1200)));
        if (goals.isEmpty() && salaries.isEmpty() && profile.stageSummary().isBlank()
                && profile.skillAssets().strengths().isBlank() && profile.skillAssets().gaps().isBlank()
                && profile.actionRoadmap().nearTerm().isBlank() && profile.actionRoadmap().longTerm().isBlank())
            throw new IllegalArgumentException("先写一个方向或一句职业定位即可");
        return profile;
    }

    public Dossier toggleLock(long rev, String section) {
        if (!SECTIONS.contains(section)) throw new IllegalArgumentException("找不到该档案板块");
        return store.write(rev, () -> {
            Dossier d = requireCurrent();
            var locks = new ArrayList<>(d.lockedSections());
            boolean unlock = locks.remove(section);
            if (!unlock) locks.add(section);
            return append(d.profile(), d.linkedTrackIds(), locks, unlock ? "解除板块锁定" : "锁定板块");
        });
    }

    public Dossier restoreVersion(long rev, long version) {
        return store.write(rev, () -> {
            var saved = store.db.query("SELECT * FROM user_career_dossier WHERE version_no=?", this::row, version)
                    .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("没有找到该版本"));
            var current = current();
            return append(saved.profile(), current == null ? List.of() : current.linkedTrackIds(),
                    current == null ? saved.lockedSections() : current.lockedSections(), "恢复版本 " + version);
        });
    }

    public Dossier derive(long rev, int index) {
        return store.write(rev, () -> {
            Dossier d = requireCurrent();
            var list = d.profile().targetDirections();
            if (index < 0 || index >= list.size()) throw new IllegalArgumentException("请重新选择方向");
            Direction target = list.get(index);
            if (store.tracks().stream().anyMatch(t -> target.name().equalsIgnoreCase(t.name())))
                throw new Conflict("求职意向中已有同名岗位，请先查看");
            Salary m = d.profile().marketAnchor().stream().filter(a -> "MONTHLY_K".equals(a.unit()))
                    .findFirst().orElse(new Salary("MONTHLY_K", null, null));
            var created = tracks.createPlannedTrack(target.name(), target.preferredJobNatures(), m.min(), m.max());
            var refs = new ArrayList<>(d.linkedTrackIds());
            refs.add(created.getId());
            return append(d.profile(), refs, d.lockedSections(), "创建求职岗位");
        });
    }

    private Dossier requireCurrent() {
        Dossier d = current();
        if (d == null) throw new IllegalArgumentException("请先建立职业档案");
        return d;
    }

    void restoreSnapshot(Dossier saved) {
        Dossier old = current();
        if (saved == null) {
            if (old != null && !old.lockedSections().isEmpty()) throw new Conflict("请先解除档案板块锁定");
            store.db.update("UPDATE user_career_dossier SET is_current=0 WHERE is_current=1");
            return;
        }
        var locks = new LinkedHashSet<>(saved.lockedSections());
        if (old != null) locks.addAll(old.lockedSections());
        append(normalize(saved.profile()), saved.linkedTrackIds(), List.copyOf(locks), "恢复快照");
    }

    private Dossier append(Profile p, List<Long> links, List<String> locks, String summary) {
        Dossier old = current();
        if (old != null) {
            var a = store.json.valueToTree(old.profile());
            var b = store.json.valueToTree(p);
            for (String key : old.lockedSections()) {
                if (!Objects.equals(a.get(key), b.get(key))) throw new Conflict("档案中有已锁定的内容，请先解除对应板块的锁定");
            }
        }
        store.db.update("UPDATE user_career_dossier SET is_current=0 WHERE is_current=1");
        String at = now();
        store.db.update("""
                INSERT INTO user_career_dossier(version_no,stage_summary,skill_assets_json,target_directions_json,
                    market_anchor_json,action_roadmap_json,linked_track_ids_json,locked_sections_json,change_summary,created_at,updated_at)
                SELECT coalesce(max(version_no),0)+1,?,?,?,?,?,?,?,?,?,? FROM user_career_dossier
                """, p.stageSummary(), store.encode(p.skillAssets()), store.encode(p.targetDirections()),
                store.encode(p.marketAnchor()), store.encode(p.actionRoadmap()), store.encode(links),
                store.encode(locks), summary, at, at);
        return current();
    }
}
