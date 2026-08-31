package com.dy.liveauction.service.registration;

import com.dy.liveauction.service.registration.dto.RegistrationVO;

import java.math.BigDecimal;
import java.util.List;

/**
 * 竞拍报名服务接口 — 保证金冻结报名与报名查询
 *
 * 职责：
 *   - 报名（冻结保证金并登记，幂等）
 *   - 报名记录查询（单条/按用户）
 *   - 冻结统计（人数、冻结总额、冻结用户列表，用于 Redis 白名单重建）
 */
public interface AuctionRegistrationService {
    /**
     * 竞拍报名：冻结保证金并登记（幂等，重复报名返回已有记录）
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名记录视图
     */
    RegistrationVO register(Long itemId, Long userId);

    /**
     * 查询用户对某拍品的报名记录
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名视图，未报名返回 null
     */
    RegistrationVO get(Long itemId, Long userId);

    /**
     * 查询用户的全部报名记录
     *
     * @param userId 用户ID
     * @return 报名视图列表
     */
    List<RegistrationVO> listByUser(Long userId);

    /**
     * 查询某拍品保证金仍冻结中的用户ID列表（重建 Redis 出价白名单用）
     *
     * @param itemId 拍品ID
     * @return 冻结中的用户ID列表
     */
    List<Long> listFrozenUserIds(Long itemId);

    /**
     * 统计某拍品的报名人数
     *
     * @param itemId 拍品ID
     * @return 报名记录数
     */
    long count(Long itemId);

    /**
     * 统计某拍品冻结的保证金总额
     *
     * @param itemId 拍品ID
     * @return 冻结保证金总额
     */
    BigDecimal sumFrozen(Long itemId);
}
