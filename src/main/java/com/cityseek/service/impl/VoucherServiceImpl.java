package com.cityseek.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.cityseek.dto.Result;
import com.cityseek.dto.request.SeckillVoucherCreateRequest;
import com.cityseek.dto.request.VoucherCreateRequest;
import com.cityseek.entity.SeckillVoucher;
import com.cityseek.entity.Voucher;
import com.cityseek.mapper.VoucherMapper;
import com.cityseek.mapper.ShopMapper;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.service.ISeckillVoucherService;
import com.cityseek.service.IVoucherService;
import com.cityseek.service.SeckillVoucherPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

@Slf4j
@Service
public class VoucherServiceImpl extends ServiceImpl<VoucherMapper, Voucher> implements IVoucherService {

    private final ISeckillVoucherService seckillVoucherService;
    private final SeckillVoucherPublisher publisher;
    private final ShopMapper shops;

    public VoucherServiceImpl(
            ISeckillVoucherService seckillVoucherService,
            SeckillVoucherPublisher publisher, ShopMapper shops) {
        this.shops = shops;
        this.seckillVoucherService = seckillVoucherService;
        this.publisher = publisher;
    }

    @Override
    public Result queryVoucherOfShop(Long shopId) {
        List<Voucher> vouchers = getBaseMapper().queryVoucherOfShop(shopId);
        return Result.ok(vouchers);
    }

    @Override
    @Transactional
    public Long createVoucher(VoucherCreateRequest request) {
        Voucher voucher = mapVoucher(request, 0);
        if (!save(voucher)) {
            throw new IllegalStateException("优惠券保存失败");
        }
        return voucher.getId();
    }

    @Override
    @Transactional
    public Long createSeckillVoucher(SeckillVoucherCreateRequest request) {
        Voucher voucher = mapVoucher(request, 1);
        if (!save(voucher)) {
            throw new IllegalStateException("优惠券保存失败");
        }
        SeckillVoucher seckillVoucher = new SeckillVoucher()
                .setVoucherId(voucher.getId())
                .setStock(request.getStock())
                .setBeginTime(request.getBeginTime())
                .setEndTime(request.getEndTime());
        if (!seckillVoucherService.save(seckillVoucher)) {
            throw new IllegalStateException("秒杀信息保存失败");
        }
        synchronizeSeckillAfterCommit(seckillVoucher);
        return voucher.getId();
    }

    private Voucher mapVoucher(VoucherCreateRequest request, int type) {
        if (shops.selectById(request.getShopId()) == null) {
            throw new ResourceNotFoundException("商铺不存在");
        }
        return new Voucher()
                .setShopId(request.getShopId())
                .setTitle(request.getTitle().trim())
                .setSubTitle(trimToNull(request.getSubTitle()))
                .setRules(trimToNull(request.getRules()))
                .setPayValue(request.getPayValue())
                .setActualValue(request.getActualValue())
                .setType(type)
                .setStatus(1);
    }

    private void synchronizeSeckillAfterCommit(SeckillVoucher voucher) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    publisher.publish(voucher);
                } catch (RuntimeException error) {
                    log.warn("Seckill voucher {} committed; publication will be retried", voucher.getVoucherId(), error);
                }
            }
        });
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
