package com.cityseek.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.cityseek.dto.Result;
import com.cityseek.dto.request.ShopCreateRequest;
import com.cityseek.dto.request.ShopUpdateRequest;
import com.cityseek.entity.Shop;

public interface IShopService extends IService<Shop> {

    Result create(ShopCreateRequest request);

    Result queryById(Long id);

    Result update(ShopUpdateRequest request);

    default Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        return queryShopByType(typeId, current, x, y, "");
    }

    Result queryShopByType(Integer typeId, Integer current, Double x, Double y, String sortBy);
}
