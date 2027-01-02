package com.zeqi.application.career;

import com.zeqi.application.diagnostics.DiagnosticLogSanitizer;
import com.zeqi.application.scoring.service.ResumeSanitizer;
import java.util.regex.Pattern;

/** 在脱敏、截断、拼接之前精准识别真实凭证与个人本机路径，避免误伤正常技术/职场表述（如 Token: 刷新机制、Cookie: 跨域、/var/log）。 */
public final class CareerPrivacy {
    private CareerPrivacy() {}

    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)(?:\\b(?:api[ _-]?(?:key|secret)|access[ _-]?token|refresh[ _-]?token|password|passwd)[\"'\\s]*[:=：]\\s*(?:\"(?:[^\"\\r\\n\\\\]|\\\\.){4,}\"|'(?:[^'\\r\\n\\\\]|\\\\.){4,}'|[A-Za-z0-9._~+/:=@#$%^&*!-]{6,})"
            + "|(?:密钥|口令|密码)[\"'\\s]*[:=：]\\s*(?:\"(?:[^\"\\r\\n\\\\]|\\\\.){4,}\"|'(?:[^'\\r\\n\\\\]|\\\\.){4,}'|[A-Za-z0-9._~+/:=@#$%^&*!-]{4,})"
            + "|\\btoken[\"'\\s]*[:=：]\\s*(?:\"[A-Za-z0-9._~+/:=@#$%^&*!-]{6,}\"|'[A-Za-z0-9._~+/:=@#$%^&*!-]{6,}'|[A-Za-z0-9._~+/:=@#$%^&*!-]{8,})"
            + "|\\bsk-[\\w-]{5,})"
    );
    private static final Pattern LOCAL_PATH = Pattern.compile(
            "(?i)(?<![a-z])[a-z]:[\\\\/](?:[^\\s\"'<>，。；;：:,()（）【】\\[\\]]| (?=[^\\s\"'<>，。；;：:,()（）【】\\[\\]]*[\\\\/.]))*"
            + "|\\\\\\\\[^\\s\\\\]+\\\\(?:[^\\s\"'<>，。；;：:,()（）【】\\[\\]]| (?=[^\\s\"'<>，。；;：:,()（）【】\\[\\]]*[\\\\/.]))*"
            + "|(?:^|\\s)/(?:home|Users|root|private|tmp)/(?:[^\\s\"'<>，。；;：:,()（）【】\\[\\]]| (?=[^\\s\"'<>，。；;：:,()（）【】\\[\\]]*[/.]))*"
    );

    public static boolean unsafe(String value) {
        return value != null && (SECRET_VALUE.matcher(value).find()
                || LOCAL_PATH.matcher(value).find()
                || DiagnosticLogSanitizer.containsCredentialsOrPath(value));
    }

    /** 仅精准替换敏感凭证和个人本机路径片段，保留同行的正常业务/技术表达。 */
    public static String redactInline(String value) {
        if (value == null || value.isEmpty()) return "";
        String out = DiagnosticLogSanitizer.redactCredentialsAndPathsInline(value);
        out = SECRET_VALUE.matcher(out).replaceAll("[已拦截敏感凭据]");
        out = LOCAL_PATH.matcher(out).replaceAll(m -> {
            String full = m.group(0);
            return !full.isEmpty() && Character.isWhitespace(full.charAt(0))
                    ? full.charAt(0) + "[已拦截本机路径]"
                    : "[已拦截本机路径]";
        });
        return out;
    }

    static boolean sensitive(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.isTextual()) return unsafe(node.textValue());
        for (var child:node) if (sensitive(child)) return true;
        return false;
    }

    public static String field(String value) {
        return value==null || unsafe(value) ? "" : ResumeSanitizer.sanitizeField(value).strip();
    }

    public static String resume(String text,String title) {
        if (text==null || text.isBlank()) return "";
        String safe=text.lines().filter(line -> !unsafe(line)).collect(java.util.stream.Collectors.joining("\n"));
        return ResumeSanitizer.sanitizeResumeWithReportForExternalAi(safe,title).sanitizedText();
    }
}
