package com.campuslab.booking.mapper;

import com.campuslab.booking.entity.LabUser;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 账号数据库访问。#{...} 通过绑定参数向 MySQL 传值。 */
@Mapper
public interface UserMapper {
    @Insert("""
            INSERT INTO lab_user (username, password_hash, role)
            VALUES (#{username}, #{passwordHash}, 'STUDENT')
            """)
    void insertStudent(@Param("username") String username, @Param("passwordHash") String passwordHash);

    @Insert("""
            INSERT INTO lab_user (username, password_hash, role)
            VALUES (#{username}, #{passwordHash}, 'ADMIN')
            """)
    void insertAdmin(@Param("username") String username, @Param("passwordHash") String passwordHash);

    @Select("SELECT id, username, password_hash, role FROM lab_user WHERE username = #{username}")
    LabUser findByUsername(@Param("username") String username);
}
