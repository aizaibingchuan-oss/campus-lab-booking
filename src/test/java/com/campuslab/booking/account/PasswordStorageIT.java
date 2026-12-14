package com.campuslab.booking.account;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 11 步的真实数据库实验，运行前先执行 sql/03-create-lab-user.sql。
 * 保留一个 step11-demo 演示账号，方便在 IDEA 数据库窗口查看。
 * 演示密码为 LabStudy123!，只用于跟练。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PasswordStorageIT {
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void storesHashAndChecksPassword() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        String demoPassword = "LabStudy123!";

        // 每次 encode 使用新的随机盐，所以同一密码得到的两个字符串通常不同。
        String firstHash = encoder.encode(demoPassword);
        String secondHash = encoder.encode(demoPassword);
        assertNotEquals(firstHash, secondHash);
        assertTrue(encoder.matches(demoPassword, firstHash));
        assertTrue(encoder.matches(demoPassword, secondHash));

        // 数据库写入哈希。演示账号已存在时保留原记录，验证可重复运行。
        jdbc.update("""
                INSERT INTO lab_user (username, password_hash, role)
                VALUES (?, ?, 'STUDENT')
                ON DUPLICATE KEY UPDATE id = lab_user.id
                """, "step11-demo", firstHash);

        String storedHash = jdbc.queryForObject(
                "SELECT password_hash FROM lab_user WHERE username = ?",
                String.class, "step11-demo");
        assertNotNull(storedHash);
        assertNotEquals(demoPassword, storedHash);

        // 校验时把用户输入和已存哈希交给 matches。
        // 哈希里包含盐和算法参数，matches 用这些信息检查输入是否正确。
        boolean correctAccepted = encoder.matches(demoPassword, storedHash);
        boolean wrongAccepted = encoder.matches("WrongPassword!", storedHash);
        assertTrue(correctAccepted);
        assertFalse(wrongAccepted);

        System.out.println("Same password, different hashes: " + !firstHash.equals(secondHash));
        System.out.println("Correct password accepted: " + correctAccepted);
        System.out.println("Wrong password accepted: " + wrongAccepted);
        System.out.println("Saved demo account: step11-demo");
    }
}
