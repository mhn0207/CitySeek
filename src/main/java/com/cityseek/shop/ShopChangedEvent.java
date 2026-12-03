package com.cityseek.shop;

import com.cityseek.entity.Shop;

import java.util.UUID;

public record ShopChangedEvent(Shop before, Shop after, boolean tracked, String changeId) {
    public ShopChangedEvent(Shop before, Shop after, boolean tracked) {
        this(before, after, tracked, UUID.randomUUID().toString());
    }
}
