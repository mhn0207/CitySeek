const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const html = fs.readFileSync(path.join(__dirname, "../../../web/shop-detail.html"), "utf8");
const pageScript = html.match(/<script>\s*([\s\S]*?)<\/script>/)[1];
const finishRequests = () => new Promise(resolve => setImmediate(resolve));
const pendingKey = (shopId, userId = 71) => `cityseek:pending-orders:${userId}:${shopId}`;

test("after the sale ends, the owner can still look up an order without a saved tab", async () => {
    const voucher = {id: 42, endTime: "2000-01-01T00:00:00Z"};
    const page = openPage({
        async get(url) {
            assert.equal(url, "/voucher-order/mine/voucher/42");
            return {data: "625000000000000003"};
        }
    });
    const card = html.match(/<div class="voucher-entry"[^>]*>/)[0];
    const condition = card.match(/v-if="([^"]+)"/)?.[1] || "true";
    assert.equal(vm.runInNewContext(condition, {v: voucher, util: page.util, isEnd: page.isEnd}), true);
    assert.match(html, /@click="lookupMyVoucher\(v\.id\)">查询我的订单/);
    await page.lookupMyVoucher(voucher.id);
    await finishRequests();
    assert.equal(page.polled.get(42), "625000000000000003");
});

function openPage(axios, storage = new Map(), shopId = "123", runTimers = false) {
    let page;
    if (!storage.has("token")) storage.set("token", "71");
    vm.runInNewContext(pageScript, {
        axios: {
            ...axios,
            async get(url, options) {
                if (url === "/user/me") {
                    assert.equal(options.optionalAuth, true);
                    return {data: {id: Number(storage.get("token"))}};
                }
                return axios.get(url, options);
            }
        },
        util: {isAuthenticated: () => true},
        setTimeout: runTimers ? callback => setImmediate(callback) : setTimeout,
        clearTimeout: runTimers ? clearImmediate : clearTimeout,
        sessionStorage: {
            getItem: key => storage.get(key),
            setItem: (key, value) => storage.set(key, value),
            removeItem: key => storage.delete(key)
        },
        Vue: function (options) {
            page = Object.assign(options.data, options.methods, {
                currentShopId: shopId,
                polled: new Map(),
                $set(target, key, value) { target[key] = value; },
                $delete(target, key) { delete target[key]; },
                $message: {info() {}, error() {}, warning() {}, success() {}}
            });
            if (!runTimers) page.pollOrderStatus = (id, order) => page.polled.set(Number(id), order.orderId);
            return page;
        }
    });
    return page;
}

test("a lost acceptance response recovers the original string ID across a refresh", async () => {
    const orderId = "625000000000000001";
    const storage = new Map();
    let posts = 0;
    const axios = {
        async post() { posts++; throw new Error("response lost"); },
        async get(url) {
            assert.equal(url, "/voucher-order/mine/voucher/42");
            return {data: orderId};
        }
    };
    const page = openPage(axios, storage);
    await page.submitVoucher(42);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("123"))), {42: null});
    await finishRequests();
    assert.equal(page.polled.get(42), orderId);
    const refreshed = openPage(axios, storage);
    await refreshed.initializeOrderSession();
    assert.equal(refreshed.polled.get(42), orderId);
    assert.equal(posts, 1);
});

test("an unknown request survives refresh and allows an explicit retry when lookup is empty", async () => {
    const storage = new Map();
    let posts = 0;
    const axios = {
        async post() {
            if (++posts === 1) throw new Error("request did not reach server");
            return {data: "625000000000000002"};
        },
        async get() { return {}; }
    };
    const page = openPage(axios, storage);
    await page.submitVoucher(42);
    await finishRequests();
    const refreshed = openPage(axios, storage);
    await refreshed.initializeOrderSession();
    await finishRequests();
    assert.equal(refreshed.pendingOrders[42].canResubmit, true);
    assert.equal(posts, 1);
    await refreshed.submitVoucher(42);
    await finishRequests();
    assert.equal(posts, 2);
    assert.equal(refreshed.polled.get(42), "625000000000000002");
});

test("a confirmed order in another shop does not erase the legacy pending order", async () => {
    const legacyKey = "cityseek:pending-order";
    const oldOrderId = "625000000000000041";
    const newOrderId = "625000000000000055";
    const storage = new Map([[legacyKey, JSON.stringify({shopId: 101, voucherId: 41, orderId: oldOrderId})]]);
    const otherShop = openPage({
        async post(url) {
            assert.equal(url, "/voucher-order/seckill/55");
            return {data: newOrderId};
        },
        async get(url) {
            if (url === "/voucher/list/202") return {data: []};
            assert.equal(url, `/voucher-order/status/${newOrderId}`);
            return {data: {status: "SUCCESS"}};
        }
    }, storage, "202", true);

    await otherShop.initializeOrderSession();
    assert.equal(Object.keys(otherShop.pendingOrders).length, 0);
    otherShop.seckill({id: 55, stock: 2, beginTime: "2000-01-01Z", endTime: "2999-01-01Z"});
    await finishRequests();
    assert.deepEqual(JSON.parse(storage.get(pendingKey("202"))), {55: newOrderId});
    await finishRequests();
    assert.equal(storage.has(pendingKey("202")), false);
    assert.equal(storage.has(legacyKey), true);

    const originalShop = openPage({async get(url) {
        assert.equal(url, `/voucher-order/status/${oldOrderId}`);
        return {data: {voucherId: 41, status: "PENDING"}};
    }}, storage, "101");
    await originalShop.initializeOrderSession();
    await finishRequests();
    assert.equal(originalShop.polled.get(41), oldOrderId);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("101"))), {41: oldOrderId});
    assert.equal(storage.has(legacyKey), false);
});

test("two vouchers in one shop track and clear their orders independently", async () => {
    const storage = new Map();
    const submitted = [];
    const page = openPage({
        async post(url) {
            const id = url.split("/").pop();
            submitted.push(id);
            return {data: `6250000000000000${id}`};
        }
    }, storage);
    const voucher = {stock: 2, beginTime: "2000-01-01Z", endTime: "2999-01-01Z"};
    page.seckill({...voucher, id: 42});
    page.seckill({...voucher, id: 42});
    page.seckill({...voucher, id: 43});
    await finishRequests();
    assert.deepEqual(submitted, ["42", "43"]);
    assert.equal(page.polled.get(42), "625000000000000042");
    assert.equal(page.polled.get(43), "625000000000000043");
    page.clearPendingOrder(42);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("123"))), {43: "625000000000000043"});
    const refreshed = openPage({}, storage);
    await refreshed.initializeOrderSession();
    assert.equal(refreshed.polled.has(42), false);
    assert.equal(refreshed.polled.get(43), "625000000000000043");
});

test("switching accounts keeps pending orders separate and verifies legacy ownership before migration", async () => {
    const original = "625000000000000042";
    const legacy = "625000000000000043";
    const legacyKey = "cityseek:pending-orders:123";
    const storage = new Map([
        ["token", "71"],
        [pendingKey("123"), JSON.stringify({42: original})],
        [legacyKey, JSON.stringify({43: legacy, 44: null})]
    ]);
    const checked = [];
    const page = openPage({async get(url) {
        checked.push([storage.get("token"), url]);
        assert.equal(url, `/voucher-order/status/${legacy}`);
        if (storage.get("token") !== "71") throw "订单不存在";
        return {data: {voucherId: 43, status: "PENDING"}};
    }}, storage);

    storage.set("token", "72");
    await page.initializeOrderSession();
    await finishRequests();
    assert.deepEqual(Object.keys(page.pendingOrders), []);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("123"))), {42: original});
    assert.deepEqual(JSON.parse(storage.get(legacyKey)), {43: legacy, 44: null});

    storage.set("token", "71");
    await page.initializeOrderSession();
    await finishRequests();
    assert.deepEqual(checked, [["72", `/voucher-order/status/${legacy}`], ["71", `/voucher-order/status/${legacy}`]]);
    assert.equal(page.polled.get(42), original);
    assert.equal(page.polled.get(43), legacy);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("123"))), {42: original, 43: legacy});
    assert.deepEqual(JSON.parse(storage.get(legacyKey)), {44: null});
});

test("an acceptance response from the previous account cannot populate the new account", async () => {
    const storage = new Map();
    let accept;
    const page = openPage({post() { return new Promise(resolve => { accept = resolve; }); }}, storage);
    await page.submitVoucher(42);
    storage.set("token", "72");
    await page.initializeOrderSession();
    accept({data: "625000000000000042"});
    await finishRequests();
    assert.deepEqual(Object.keys(page.pendingOrders), []);
    assert.equal(storage.has(pendingKey("123", 72)), false);
    assert.deepEqual(JSON.parse(storage.get(pendingKey("123"))), {42: null});
});

test("a slower voucher list response cannot overwrite newer stock", async () => {
    const responses = [];
    const page = openPage({get() { return new Promise(resolve => responses.push(resolve)); }});
    const earlier = page.queryVoucher("123");
    const later = page.queryVoucher("123");
    responses[1]({data: [{id: 42, stock: 0}]});
    await later;
    responses[0]({data: [{id: 42, stock: 1}]});
    await earlier;
    assert.equal(page.vouchers[0].stock, 0);
});
