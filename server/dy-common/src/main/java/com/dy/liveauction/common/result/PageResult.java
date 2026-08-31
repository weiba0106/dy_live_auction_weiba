package com.dy.liveauction.common.result;

import lombok.Data;

import java.util.List;

/**
 * 分页返回体
 *
 * 字段约定：
 *   - total: 符合条件的总记录数
 *   - page:  当前页码（1 起始）
 *   - size:  每页大小
 *   - list:  当前页数据
 */
@Data
public class PageResult<T> {

    private long total;
    private long page;
    private long size;
    private List<T> list;

    /**
     * 静态工厂方法，组装分页结果
     *
     * @param total 总记录数
     * @param page  当前页码
     * @param size  每页大小
     * @param list  当前页数据
     * @return 分页结果
     */
    public static <T> PageResult<T> of(long total, long page, long size, List<T> list) {
        PageResult<T> r = new PageResult<>();
        r.total = total;
        r.page = page;
        r.size = size;
        r.list = list;
        return r;
    }
}
