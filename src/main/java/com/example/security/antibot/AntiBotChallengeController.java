package com.example.security.antibot;

import com.example.entity.CustomUserDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping({"/ops/anti-bot", "/admin/anti-bot"})
@PreAuthorize("hasRole('ADMIN') or hasRole('SUPER_ADMIN')")
public class AntiBotChallengeController {

    private final AntiBotChallengeService challengeService;
    private final RecaptchaVerificationService recaptchaVerificationService;
    private final AntiBotProperties properties;

    public AntiBotChallengeController(AntiBotChallengeService challengeService,
                                      RecaptchaVerificationService recaptchaVerificationService,
                                      AntiBotProperties properties) {
        this.challengeService = challengeService;
        this.recaptchaVerificationService = recaptchaVerificationService;
        this.properties = properties;
    }

    @GetMapping("/challenge")
    public Map<String, Object> challenge(HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        return challengeService.issueChallenge(session.getId());
    }

    @PostMapping("/captcha/challenge")
    public Map<String, Object> captchaChallenge() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("v2SiteKey", properties.getRecaptchaV2SiteKey() == null ? "" : properties.getRecaptchaV2SiteKey());
        out.put("v3SiteKey", properties.getRecaptchaSiteKey() == null ? "" : properties.getRecaptchaSiteKey());
        out.put("message", "请完成人机验证");
        return out;
    }

    @PostMapping("/captcha/verify")
    public ResponseEntity<Map<String, Object>> captchaVerify(@RequestBody(required = false) Map<String, Object> body,
                                                             HttpServletRequest request) {
        Map<String, Object> out = new LinkedHashMap<>();
        String token = body == null ? null : stringVal(body.get("token"));
        String version = body == null ? "v2" : stringVal(body.get("version"));
        boolean ok;
        if ("v3".equalsIgnoreCase(version)) {
            ok = recaptchaVerificationService.verifyV3(token, request.getRemoteAddr());
        } else {
            ok = recaptchaVerificationService.verifyV2(token, request.getRemoteAddr());
            // 无 v2 key 时：允许「二次静默 v3」或纯确认票据（仅当未强制 captcha）
            if (!ok && !properties.hasRecaptchaV2Keys()) {
                if (StringUtils.hasText(token) && properties.hasRecaptchaV3Keys()) {
                    ok = recaptchaVerificationService.verifyV3(token, request.getRemoteAddr());
                } else if (!properties.isCaptchaRequired()) {
                    ok = true;
                }
            }
        }
        if (!ok) {
            out.put("success", false);
            out.put("message", "人机验证失败");
            return ResponseEntity.status(403).body(out);
        }
        Long userId = currentUserId();
        String pass = recaptchaVerificationService.issueCaptchaPass(userId == null ? 0L : userId);
        out.put("success", true);
        out.put("captchaPass", pass);
        out.put("message", "验证通过");
        return ResponseEntity.ok(out);
    }

    private static Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CustomUserDetails cud) {
            return cud.getId();
        }
        return null;
    }

    private static String stringVal(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
