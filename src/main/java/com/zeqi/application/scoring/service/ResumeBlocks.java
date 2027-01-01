package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.ResumeModels.*;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只识别明确的 Markdown 经历标题、要点和简介。日期、学历与其他未知行原样保留。 */
final class ResumeBlocks {
    private static final Set<String> EXPERIENCE = Set.of("工作经历","工作经验","工作履历","职业经历","实习经历",
            "工作/实习经历","项目经历","项目经验","核心项目经历","核心项目与工作经历","校园经历","Work Experience","Experience","Projects");
    private static final Set<String> SUMMARY = Set.of("个人简介","个人优势","个人概要","自我评价","个人总结","Summary");
    private static final Set<String> EXAMPLES = Set.of("公司名称 · 职位（2023.01 - 至今）","代表项目名称（担任角色 · 2023.06 - 2024.12）",
            "负责的核心业务与职责","取得的可量化成果（如业绩增长 / 效率提升）","项目背景、核心职责与落地结果",
            "在这里写下你的核心优势、从业经验与量化成果（200~300字）。","核心技能 1、核心技能 2、核心技能 3","本科 / 专业（毕业年份）");
    record Point(String id, String heading, int line, String text) {}
    private final List<String> lines;
    final Map<String,Point> points = new LinkedHashMap<>();
    private final List<List<Point>> groups = new ArrayList<>();
    private int summaryLine = -1;
    private boolean hasSummary;

    ResumeBlocks(String input) {
        lines = new ArrayList<>(input.lines().filter(l -> !EXAMPLES.contains(unmark(l))).toList());
        String header = "";
        boolean work = false, summary = false;
        List<Point> group = null;
        for (int i=0; i<lines.size(); i++) {
            String t = lines.get(i).strip();
            if (t.startsWith("## ") || t.startsWith("# ")) {
                String section = unmark(t);
                work = EXPERIENCE.contains(section);
                summary = SUMMARY.contains(section);
                hasSummary |= summary;
                group = null;
            } else if (t.startsWith("### ") || t.startsWith("#### ")) {
                header = unmark(t);
                group = work && !header.isBlank() ? new ArrayList<>() : null;
                if (group != null) groups.add(group);
                summary = false;
            } else if (summary && !t.isBlank()) {
                if (summaryLine == -1) summaryLine = i;
                else summaryLine = -2;
            } else if (group != null && bullet(t) && !t.startsWith("- **") && !unmark(t).isBlank()) {
                String id = UUID.nameUUIDFromBytes((header + "\n" + t + "\n" + group.size())
                        .getBytes(StandardCharsets.UTF_8)).toString();
                if (points.containsKey(id)) { points.clear(); groups.clear(); return; }
                var point = new Point(id,header,i,unmark(t));
                points.put(id,point);
                group.add(point);
            }
        }
    }

    private static boolean bullet(String t) {
        return t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ");
    }
    private static String unmark(String line) {
        String t = line.strip();
        if (t.startsWith("#")) return t.substring(t.indexOf(' ')+1).strip();
        return bullet(t) ? t.substring(2).strip() : t;
    }

    String original() { return String.join("\n", lines).strip(); }
    // 重排只接管明确的画像章节，未匹配的项目和原文经历留在原位。
    String preserveForLayout(ParsedResumeDraftDto draft, List<ParsedResumeProjectDto> projects) {
        var kept = new ArrayList<String>();
        boolean hasSkills = (draft.getCoreSkills()!=null && !draft.getCoreSkills().isEmpty())
                || (draft.getBonusSkills()!=null && !draft.getBonusSkills().isEmpty());
        boolean managedProjects = false, skip = false;
        String heading = null;
        for (String line : lines) {
            String t = line.strip();
            if (t.startsWith("# ") || t.startsWith("> ")) continue;
            if (t.startsWith("## ")) {
                String name = unmark(t);
                managedProjects = Set.of("项目经历","项目经验","核心项目经历","核心项目与工作经历","Projects").contains(name);
                skip = (SUMMARY.contains(name) && !Objects.toString(draft.getSummaryText(),"").isBlank())
                        || ("核心技能".equals(name) && hasSkills);
                heading = line;
                continue;
            }
            if (t.startsWith("### ")) {
                String title = unmark(t);
                skip = managedProjects && projects.stream().anyMatch(p -> sameEntry(title,p,true));
            }
            if (skip || (heading!=null && t.isEmpty())) continue;
            if (heading!=null) {
                kept.add(heading);
                heading = null;
            }
            kept.add(line);
        }
        return String.join("\n",kept).strip();
    }

    static boolean alreadyInText(String preserved, ParsedResumeProjectDto p) {
        return preserved.lines().anyMatch(line -> sameEntry(line,p,false));
    }

    private static boolean sameEntry(String line, ParsedResumeProjectDto p, boolean managed) {
        String name = compact(p.getName());
        String text = compact(line);
        if (name.isEmpty() || !text.contains(name)) return false;
        String period = compact(p.getPeriod());
        String role = compact(p.getRole());
        if (managed && !(text.equals(name) || text.startsWith(name+"（") || text.startsWith(name+"("))) return false;
        if (text.equals(name) || (managed && !text.matches(".*[0-9]{4}.*"))) return true;
        if (!period.isEmpty() && text.matches(".*[0-9]{4}.*")) return text.contains(period);
        return role.isEmpty() || text.contains(role);
    }

    private static String compact(String value) {
        return Objects.toString(value,"").replaceAll("[\\s　·.年月/\\-—–~～至]","").toLowerCase(Locale.ROOT);
    }

    boolean structured() { return !points.isEmpty(); }
    JSONArray anchors() {
        var out = new JSONArray();
        points.values().forEach(p -> out.put(new JSONObject().put("sourceId",p.id())
                .put("experience",p.heading()).put("original",p.text())));
        return out;
    }

    private Point unique(String text) {
        if (text.isBlank()) return null;
        var hits = points.values().stream().filter(p -> p.text().equals(text.strip())).limit(2).toList();
        return hits.size()==1 ? hits.getFirst() : null;
    }

    /** 不接受任职块之间的移动。只在同一经历、同一连续要点组全部有有效顺序时调整顺序。 */
    String render(JSONObject root, ResumeTailorWorkbenchDto dto, Map<String,String> facts, boolean answered) {
        var changes = new ArrayList<ResumeChange>();
        var assigned = new LinkedHashMap<String,String>();
        var used = new LinkedHashSet<String>();
        var invalid = new LinkedHashSet<String>();
        JSONArray edits = root.optJSONArray("rewriteSuggestions");
        if (edits != null) for (int i=0;i<edits.length();i++) {
            JSONObject e = edits.optJSONObject(i);
            if (e == null) continue;
            String key = e.optString("sourceId","");
            Point p = key.isBlank() ? unique(e.optString("originalFocus","")) : points.get(key);
            String after = clean(e.optString("suggestedRewrite",""));
            while (bullet(after)) after = unmark(after);
            if (p == null || assigned.containsKey(p.id()) || after.isBlank() || after.lines().count()!=1
                    || after.startsWith("#") || after.startsWith("建议") || after.length()>420) continue;
            var ids = new LinkedHashSet<String>();
            ids.add(p.id());
            var evidence = e.optJSONArray("evidenceIds");
            boolean supported = true;
            if (evidence != null) for (int j=0;j<evidence.length();j++) {
                String id = evidence.optString(j);
                if (!p.id().equals(id) && !facts.containsKey(id) && !(answered && "ANSWER".equals(id))) {
                    supported=false; invalid.add(id);
                }
                ids.add(id);
            }
            if (!supported) continue;
            ids.stream().filter(facts::containsKey).forEach(used::add);
            assigned.put(p.id(),after);
            if (!after.equals(p.text())) changes.add(new ResumeChange(p.id(), p.text(),after,
                    clean(e.optString("rationale","")),List.copyOf(ids)));
        }
        if (!invalid.isEmpty()) dto.getWarnings().add("部分改写引用了无法核实的资料，已保留原句。");
        var result = new ArrayList<>(lines);
        int groupsChanged = 0;
        for (var group : groups) {
            if (group.isEmpty()) continue;
            var order = group.stream().filter(p -> assigned.containsKey(p.id())).toList();
            if (order.isEmpty()) continue;
            groupsChanged++;
            boolean reorder = order.size()==group.size() && group.getLast().line()-group.getFirst().line()+1==group.size();
            var sorted = reorder ? assigned.keySet().stream().map(points::get).filter(group::contains).toList() : group;
            for (int i=0;i<group.size();i++) {
                var pt = sorted.get(i);
                if (assigned.containsKey(pt.id())) result.set(group.get(i).line(), "- "+assigned.get(pt.id()));
            }
        }
        String summary = clean(dto.getTailoredSummary());
        if (structured() && !summary.isBlank() && summary.lines().count()==1 && (summaryLine>=0 || !hasSummary)) {
            String before = summaryLine>=0 ? lines.get(summaryLine) : "";
            if (!summary.equals(before)) {
                if (summaryLine>=0) result.set(summaryLine,summary);
                else result.add(!result.isEmpty() && result.getFirst().startsWith("# ") ? 1 : 0, "\n## 个人简介\n"+summary+"\n");
                changes.addFirst(new ResumeChange("SUMMARY",before,summary,"突出与目标方向相关的能力",List.of()));
            }
        }
        dto.setChanges(changes);
        dto.setUsedFactIds(new ArrayList<>(used));
        dto.setProtectedExperiences(groups.size());
        String output = String.join("\n",result).strip();
        if (!structured()) {
            dto.setGenerationMode("FULL");
            dto.getWarnings().add("这份原件排版较特殊，请重点核对公司名称、任职时间、学历与数字。");
            String full = clean(root.optString("tailoredMarkdown",""));
            // 素材已在写作前逐条核验。待复核条目不影响其余改写和追问回答。
            if (!full.isBlank()) {
                output = full;
                JSONArray references = root.optJSONArray("usedFactIds");
                if (references!=null) for (int i=0;i<references.length();i++) {
                    String id = references.optString(i);
                    if (facts.containsKey(id) && !dto.getUsedFactIds().contains(id)) dto.getUsedFactIds().add(id);
                }
            }
            dto.setChangeSummary(full.isBlank() ? "未返回完整正文，已保留原稿" : "全文优化 · 请对照原稿核对事实");
        } else {
            dto.setGenerationMode("LOCKED");
            dto.setChangeSummary("保留 "+groups.size()+" 段经历标题 · 调整 "+groupsChanged+" 段经历 · 引用 "+used.size()+" 条已确认素材");
        }
        return TailorWorkspace.checkedMarkdown(output);
    }

    static String clean(String text) { return ResumeSanitizer.sanitizeForExternalAi(Objects.toString(text,"").strip()); }
}
