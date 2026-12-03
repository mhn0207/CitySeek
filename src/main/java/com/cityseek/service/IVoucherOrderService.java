package com.cityseek.service;

import com.cityseek.dto.Result;
import com.cityseek.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);

    Result queryOrderStatus(Long orderId);

    Result findMyOrderForVoucher(Long voucherId);
}
