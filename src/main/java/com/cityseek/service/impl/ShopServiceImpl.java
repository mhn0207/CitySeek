package com.cityseek.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.cityseek.dto.Result;
import com.cityseek.dto.request.ShopCreateRequest;
import com.cityseek.dto.request.ShopUpdateRequest;
import com.cityseek.entity.Shop;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.mapper.ShopMapper;
import com.cityseek.mapper.ShopTypeMapper;
import com.cityseek.service.IShopService;
import com.cityseek.shop.ShopChangedEvent;
import com.cityseek.shop.ShopGeoReconciliationService;
import com.cityseek.shop.ShopGeoWriteLock;
import com.cityseek.utils.CacheClient;
import com.cityseek.utils.SystemConstants;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Distance;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.cityseek.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.cityseek.utils.RedisConstants.CACHE_SHOP_TTL;
import static com.cityseek.utils.RedisConstants.SHOP_GEO_KEY;

@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    private static final int MAX_GEO_CANDIDATES = 4096;
    private static final int EXTRA_GEO_CANDIDATES = 32;
    private static final int NEARBY_RADIUS_METRES = 5000;
    // Same spherical radius as ShopMapper's exact distance calculation.
    private static final double EARTH_RADIUS_METRES = 6372797.560856;
    // Redis stores the centre of a 26-bit cell on each axis (under 0.5 m from the source).
    private static final double GEO_ERROR_METRES = 1.0;
    private final StringRedisTemplate redisTemplate;
    private final CacheClient cacheClient;
    private final ApplicationEventPublisher eventPublisher;
    private final ShopGeoWriteLock geoWriteLock;
    private final ShopGeoReconciliationService geoReconciliation;
    private final ShopTypeMapper shopTypes;

    public ShopServiceImpl(
            StringRedisTemplate redisTemplate,
            CacheClient cacheClient,
            ApplicationEventPublisher eventPublisher,
            ShopGeoWriteLock geoWriteLock,
            ShopGeoReconciliationService geoReconciliation,
            ShopTypeMapper shopTypes) {
        this.redisTemplate = redisTemplate;
        this.cacheClient = cacheClient;
        this.eventPublisher = eventPublisher;
        this.geoWriteLock = geoWriteLock;
        this.geoReconciliation = geoReconciliation;
        this.shopTypes = shopTypes;
    }

    @Override
    public Result queryById(Long id) {
        Shop shop = cacheClient.queryWithMutex(
                CACHE_SHOP_KEY, id, Shop.class, this::getById,
                CACHE_SHOP_TTL, TimeUnit.MINUTES);
        return shop == null ? Result.fail("店铺不存在！") : Result.ok(shop);
    }

    @Override
    public Result create(ShopCreateRequest request) {
        return geoWriteLock.writeShop(() -> createShop(request));
    }

    private Result createShop(ShopCreateRequest request) {
        requireShopType(request.getTypeId());
        Shop shop = new Shop()
                .setName(request.getName().trim())
                .setTypeId(request.getTypeId())
                .setImages(request.getImages().trim())
                .setArea(trimToNull(request.getArea()))
                .setAddress(request.getAddress().trim())
                .setX(request.getX())
                .setY(request.getY())
                .setAvgPrice(request.getAvgPrice())
                .setOpenHours(trimToNull(request.getOpenHours()))
                .setSold(0)
                .setComments(0)
                .setScore(0);
        if (!save(shop)) {
            throw new IllegalStateException("店铺保存失败");
        }
        eventPublisher.publishEvent(new ShopChangedEvent(null, copyShop(shop), geoReconciliation.beginChange()));
        return Result.ok(shop.getId());
    }

    @Override
    public Result update(ShopUpdateRequest request) {
        return geoWriteLock.writeShop(() -> updateShop(request));
    }

    private Result updateShop(ShopUpdateRequest request) {
        Shop before = getById(request.getId());
        if (before == null) {
            throw new ResourceNotFoundException("店铺不存在");
        }
        Shop patch = new Shop().setId(request.getId());
        if (request.getName() != null) {
            patch.setName(request.getName().trim());
        }
        if (request.getTypeId() != null) {
            requireShopType(request.getTypeId());
            patch.setTypeId(request.getTypeId());
        }
        if (request.getImages() != null) {
            patch.setImages(request.getImages().trim());
        }
        if (request.getArea() != null) {
            patch.setArea(request.getArea().trim());
        }
        if (request.getAddress() != null) {
            patch.setAddress(request.getAddress().trim());
        }
        if (request.getX() != null) {
            patch.setX(request.getX());
        }
        if (request.getY() != null) {
            patch.setY(request.getY());
        }
        if (request.getAvgPrice() != null) {
            patch.setAvgPrice(request.getAvgPrice());
        }
        if (request.getOpenHours() != null) {
            patch.setOpenHours(request.getOpenHours().trim());
        }
        if (!updateById(patch)) {
            throw new IllegalStateException("店铺更新失败");
        }
        Shop after = getById(request.getId());
        if (after == null) {
            throw new IllegalStateException("店铺更新后无法读取");
        }
        eventPublisher.publishEvent(new ShopChangedEvent(copyShop(before), copyShop(after), geoReconciliation.beginChange()));
        return Result.ok();
    }

    private void requireShopType(Long typeId) {
        if (typeId == null || typeId <= 0 || shopTypes.selectById(typeId) == null) {
            throw new ResourceNotFoundException("商铺分类不存在");
        }
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y, String sortBy) {
        if (typeId == null || current == null || current < 1) {
            return Result.fail("分页参数不合法");
        }
        boolean distanceOrder = sortBy == null || sortBy.isEmpty() || "distance".equals(sortBy);
        if (!distanceOrder && !"comments".equals(sortBy) && !"score".equals(sortBy)) {
            return Result.fail("排序方式不合法");
        }
        QueryWrapper<Shop> filter = new QueryWrapper<Shop>().eq("type_id", typeId);
        if (!distanceOrder) {
            filter.orderByDesc(sortBy);
        }
        filter.orderByAsc("id");
        Page<Shop> page = new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE, false);
        if (x == null || y == null) {
            return Result.ok(baseMapper.selectPage(page, filter).getRecords());
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(x) > 180 || Math.abs(y) > 85.05112878) {
            return Result.fail("坐标超出附近检索支持范围");
        }
        long from = (current.longValue() - 1) * SystemConstants.DEFAULT_PAGE_SIZE;
        List<Long> candidates = distanceOrder ? distanceCandidates(typeId, x, y, from) : null;
        if (candidates != null && candidates.isEmpty()) {
            return Result.ok(List.of());
        }
        double longitudeDelta = candidates == null ? nearbyLongitudeDelta(y) : 0;
        return Result.ok(baseMapper.selectNearbyPage(typeId, x, y, distanceOrder ? "distance" : sortBy,
                SystemConstants.DEFAULT_PAGE_SIZE, from, candidates, x - longitudeDelta, x + longitudeDelta));
    }

    private static double nearbyLongitudeDelta(double latitude) {
        // Bound the spherical cap at its east/west tangent, with a margin for rounding.
        double angularRadius = NEARBY_RADIUS_METRES / EARTH_RADIUS_METRES;
        return Math.toDegrees(Math.asin(Math.sin(angularRadius) / Math.cos(Math.toRadians(latitude)))) + 1e-7;
    }

    // A null restriction lets MySQL rank the whole radius with the same (distance, id) order.
    private List<Long> distanceCandidates(int typeId, double x, double y, long from) {
        long end = from + SystemConstants.DEFAULT_PAGE_SIZE;
        // Redis GEO can omit members at +180 longitude or its maximum latitude.
        // At supported latitudes 5 km spans <0.53 degrees longitude and <0.045 latitude.
        if (end >= MAX_GEO_CANDIDATES || Math.abs(x) >= 179.4 || Math.abs(y) >= 85.0) {
            return null;
        }
        geoReconciliation.initializeIfNeeded();
        String geoKey = SHOP_GEO_KEY + typeId;
        int pageEnd = (int) end;
        int limit = pageEnd + 1;
        int expandedLimit = Math.min(MAX_GEO_CANDIDATES, limit + EXTRA_GEO_CANDIDATES);
        while (true) {
            var args = RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance()
                    .sortAscending().limit(limit);
            var results = redisTemplate.opsForGeo().search(geoKey, GeoReference.fromCoordinate(x, y),
                    new Distance(NEARBY_RADIUS_METRES + GEO_ERROR_METRES), args);
            // A missing key also produces an empty search result. Verify it in MySQL,
            // since a separately checked key could have been published after the search.
            if (results == null || results.getContent().isEmpty()) {
                return null;
            }
            var matches = results.getContent();
            if (matches.size() <= from) {
                return List.of();
            }
            int cutoff = matches.size();
            if (matches.size() == limit) {
                // Compare with the original page tail. A later hit beyond both error
                // margins cannot outrank any of the first pageEnd candidates.
                double tail = matches.get(pageEnd - 1).getDistance().getValue();
                cutoff = pageEnd;
                while (cutoff < matches.size()
                        && matches.get(cutoff).getDistance().getValue() - tail <= 2 * GEO_ERROR_METRES) {
                    cutoff++;
                }
                if (cutoff == limit) {
                    if (limit == expandedLimit) {
                        return null;
                    }
                    limit = expandedLimit;
                    continue;
                }
            }
            return matches.stream().limit(cutoff)
                    .map(hit -> Long.valueOf(hit.getContent().getName())).toList();
        }
    }

    private Shop copyShop(Shop source) {
        return new Shop()
                .setId(source.getId())
                .setName(source.getName())
                .setTypeId(source.getTypeId())
                .setImages(source.getImages())
                .setArea(source.getArea())
                .setAddress(source.getAddress())
                .setX(source.getX())
                .setY(source.getY())
                .setAvgPrice(source.getAvgPrice())
                .setSold(source.getSold())
                .setComments(source.getComments())
                .setScore(source.getScore())
                .setOpenHours(source.getOpenHours())
                .setCreateTime(source.getCreateTime())
                .setUpdateTime(source.getUpdateTime());
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
