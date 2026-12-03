package com.cityseek.service;

import com.cityseek.entity.SeckillVoucher;
import com.cityseek.mapper.SeckillVoucherMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.List;

import static com.cityseek.utils.RedisConstants.SECKILL_BEGIN_KEY;
import static com.cityseek.utils.RedisConstants.SECKILL_END_KEY;
import static com.cityseek.utils.RedisConstants.SECKILL_STOCK_KEY;

@Slf4j
@Component
public class SeckillVoucherPublisher {
    private static final DefaultRedisScript<Long> PUBLISH_SCRIPT = new DefaultRedisScript<>();
    static {
        PUBLISH_SCRIPT.setLocation(new ClassPathResource("seckill-publish.lua"));
        PUBLISH_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SeckillVoucherMapper mapper;

    public SeckillVoucherPublisher(StringRedisTemplate redis, SeckillVoucherMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    public void publish(SeckillVoucher voucher) {
        Long id = voucher.getVoucherId();
        ZoneId zone = ZoneId.systemDefault();
        long begin = voucher.getBeginTime().atZone(zone).toInstant().toEpochMilli();
        long end = voucher.getEndTime().atZone(zone).toInstant().toEpochMilli();
        Long result = redis.execute(PUBLISH_SCRIPT,
                List.of(SECKILL_STOCK_KEY + id, SECKILL_BEGIN_KEY + id, SECKILL_END_KEY + id),
                voucher.getStock().toString(), Long.toString(begin), Long.toString(end));
        if (!Long.valueOf(1L).equals(result)) {
            throw new IllegalStateException("秒杀活动发布失败: " + id);
        }
    }

    @Scheduled(fixedDelayString = "${app.redis.seckill-publication-interval:5s}")
    public void retryPending() {
        List<SeckillVoucher> pending = mapper.selectList(Wrappers.<SeckillVoucher>lambdaQuery()
                .eq(SeckillVoucher::getRedisPublished, false)
                .orderByAsc(SeckillVoucher::getVoucherId).last("LIMIT 100"));
        for (SeckillVoucher voucher : pending) {
            try {
                publish(voucher);
                mapper.update(null, Wrappers.<SeckillVoucher>lambdaUpdate()
                        .set(SeckillVoucher::getRedisPublished, true)
                        .eq(SeckillVoucher::getVoucherId, voucher.getVoucherId())
                        .eq(SeckillVoucher::getRedisPublished, false));
            } catch (RuntimeException error) {
                log.warn("Will retry publication of seckill voucher {}", voucher.getVoucherId(), error);
                // Redis is shared by all vouchers. Retry on the next tick instead of tying up the scheduler.
                break;
            }
        }
    }
}
