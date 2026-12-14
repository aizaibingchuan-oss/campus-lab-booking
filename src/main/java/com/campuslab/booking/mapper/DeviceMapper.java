package com.campuslab.booking.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campuslab.booking.entity.LabDevice;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 设备表的数据库访问接口。BaseMapper 已经提供 selectById 等基本操作。 */
@Mapper
public interface DeviceMapper extends BaseMapper<LabDevice> {
    @Select("SELECT id FROM lab_device WHERE id = #{id} FOR UPDATE")
    Long lockId(long id);
}
