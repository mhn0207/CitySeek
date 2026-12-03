package com.cityseek.config;

import com.cityseek.entity.SeckillVoucher;
import com.cityseek.entity.VoucherOrder;
import com.cityseek.service.ISeckillVoucherService;
import com.cityseek.service.SeckillVoucherPublisher;
import com.cityseek.service.IVoucherOrderService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import static com.cityseek.utils.RedisConstants.SECKILL_ORDER_KEY;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "initialize-cache", havingValue = "true", matchIfMissing = true)
public class RedisDataInitializer implements ApplicationRunner {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private SeckillVoucherPublisher publisher;

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Override
    public void run(ApplicationArguments args) {
        initializeSeckillVouchers();
        initializeVoucherOrders();
        log.info("Redis derived data initialization completed");
    }

    private void initializeSeckillVouchers() {
        for (SeckillVoucher voucher : seckillVoucherService.list()) {
            publisher.publish(voucher);
        }
    }

    private void initializeVoucherOrders() {
        for (VoucherOrder order : voucherOrderService.list()) {
            stringRedisTemplate.opsForSet().add(
                    SECKILL_ORDER_KEY + order.getVoucherId(), order.getUserId().toString());
        }
    }
}
