package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.FundFlow;
import org.apache.ibatis.annotations.Mapper;

/**
 * 资金流水 Mapper — 无自定义 SQL，幂等靠表级唯一键 uk_fund_flows_biz_type(biz_no, type)：
 * 重复插入命中唯一键约束即视为已执行，调用方捕获 DuplicateKeyException 后直接返回成功
 */
@Mapper
public interface FundFlowMapper extends BaseMapper<FundFlow> {
}
