package com.campuslab.booking.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** 一条 lab_device 表记录对应一个 LabDevice 对象。 */
@TableName("lab_device")
public class LabDevice {

    // 第 7 步建表时把 id 设成了自增主键，这里告诉 MyBatis-Plus 使用相同规则。
    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String location;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }
}
