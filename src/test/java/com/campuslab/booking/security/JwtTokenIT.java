package com.campuslab.booking.security;

import com.campuslab.booking.dto.RegisteredUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 第 14 步实验，读取正常令牌，然后修改角色字段并验证原签名失效。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JwtTokenIT {
    @Autowired
    private JwtTokenService tokens;
    @Autowired
    private JwtDecoder decoder;

    @Test
    void readsClaimsAndRejectsTampering() {
        String token = tokens.issue(new RegisteredUser(1, "step14-demo", "STUDENT"));
        Jwt decoded = decoder.decode(token);
        assertEquals("1", decoded.getSubject());
        assertEquals("step14-demo", decoded.getClaimAsString("username"));
        assertEquals(List.of("STUDENT"), decoded.getClaimAsStringList("roles"));
        assertEquals(Duration.ofHours(2), Duration.between(decoded.getIssuedAt(), decoded.getExpiresAt()));

        // 临时修改第二段的角色，第三段仍使用服务器最初生成的签名。
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String changedPayload = payload.replace("\"STUDENT\"", "\"ADMIN\"");
        parts[1] = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(changedPayload.getBytes(StandardCharsets.UTF_8));
        assertThrows(JwtException.class, () -> decoder.decode(String.join(".", parts)));

        System.out.println("sub=" + decoded.getSubject() + ", roles=" + decoded.getClaimAsStringList("roles"));
        System.out.println("JWT lifetime: 2 hours");
        System.out.println("Modified role: signature verification rejected");
    }
}
