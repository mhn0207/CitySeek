package com.cityseek.service.impl;

import com.cityseek.dto.request.ShopCreateRequest;
import com.cityseek.entity.Shop;
import com.cityseek.mapper.ShopMapper;
import com.cityseek.shop.ShopChangedEvent;
import com.cityseek.shop.ShopGeoWriteLock;
import com.cityseek.shop.ShopGeoReconciliationService;
import com.cityseek.utils.CacheClient;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShopServiceImplTest {

    @SuppressWarnings("unchecked")
    @Test
    void distanceFirstPageChecksOneExtraCandidateAndOnlyRanksFiveIdsInTheDatabase() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        GeoOperations<String, String> geo = mock(GeoOperations.class);
        when(redis.opsForGeo()).thenReturn(geo);
        var hits = IntStream.rangeClosed(1, 6)
                .mapToObj(id -> new GeoResult<>(new GeoLocation<>(String.valueOf(id), new Point(120.0, 30.0)),
                        new Distance(id * 10.0))).toList();
        when(geo.search(eq("shop:geo:1"), any(GeoReference.class), any(Distance.class),
                argThat(args -> Long.valueOf(6).equals(args.getLimit())))).thenReturn(new GeoResults<>(hits));
        ShopMapper mapper = mock(ShopMapper.class);
        ShopServiceImpl service = new ShopServiceImpl(redis, mock(CacheClient.class),
                mock(ApplicationEventPublisher.class), mock(ShopGeoWriteLock.class), mock(ShopGeoReconciliationService.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        service.queryShopByType(1, 1, 120.0, 30.0, "distance");
        verify(mapper).selectNearbyPage(1, 120.0, 30.0, "distance", 5, 0L, List.of(1L, 2L, 3L, 4L, 5L));
    }

    @Test
    void initializesSystemStatisticsInsteadOfAcceptingClientValues() {
        ShopMapper mapper = mock(ShopMapper.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ShopGeoWriteLock lock = mock(ShopGeoWriteLock.class);
        when(lock.writeShop(any())).thenAnswer(call -> call.getArgument(0, Supplier.class).get());
        ShopServiceImpl service = new ShopServiceImpl(
                mock(StringRedisTemplate.class), mock(CacheClient.class), publisher, lock, mock(ShopGeoReconciliationService.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        when(mapper.insert(any(Shop.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, Shop.class).setId(99L);
            return 1;
        });

        ShopCreateRequest request = new ShopCreateRequest();
        request.setName(" mapped shop ");
        request.setTypeId(1L);
        request.setImages(" /shop.jpg ");
        request.setAddress(" mapped address ");
        request.setX(-73.9);
        request.setY(-33.8);
        service.create(request);

        verify(mapper).insert(org.mockito.ArgumentMatchers.argThat((Shop shop) -> {
            assertEquals("mapped shop", shop.getName());
            assertEquals(0, shop.getSold());
            assertEquals(0, shop.getComments());
            assertEquals(0, shop.getScore());
            return true;
        }));
        verify(publisher).publishEvent(any(ShopChangedEvent.class));
    }
}
