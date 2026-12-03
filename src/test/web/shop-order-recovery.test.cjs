const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const html = fs.readFileSync(path.join(__dirname, "../../../web/shop-detail.html"), "utf8");
const pageScript = html.match(/<script>\s*([\s\S]*?)<\/script>/)[1];
const finishRequests = () => new Promise(resolve => setImmediate(resolve));

test("after the sale ends, the owner can still look up an order without a saved tab", async () => {
    const voucher = {id: 42, endTime: "2000-01-01T00:00:00Z"};
    const page = openPage({
        async get(url) {
            assert.equal(url, "/voucher-order/mine/voucher/42");
            return {data: "625000000000000003"};
        }
    });
    const card = html.match(/<div class="voucher-box"[^>]*>/)[0];
    const condition = card.match(/v-if="([^"]+)"/)?.[1] || "true";
    assert.equal(vm.runInNewContext(condition, {v: voucher, util: page.util, isEnd: page.isEnd}), true);
    assert.match(html, /@click="lookupMyVoucher\(v\.id\)">查询我的订单/);
    page.lookupMyVoucher(voucher.id);
    await finishRequests();
    assert.equal(page.polledId, "625000000000000003");
});

function openPage(axios, storage = new Map()) {
    let page;
    vm.runInNewContext(pageScript, {
        axios,
        util: {isAuthenticated: () => true},
        sessionStorage: {
            getItem: key => storage.get(key),
            setItem: (key, value) => storage.set(key, value),
            removeItem: key => storage.delete(key)
        },
        Vue: function (options) {
            page = Object.assign(options.data, options.methods, {
                currentShopId: "123",
                $message: {info() {}, error() {}},
                pollOrderStatus(id) { this.polledId = id; }
            });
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
    page.submitVoucher(42);
    assert.equal(JSON.parse(storage.get("cityseek:pending-order")).voucherId, 42);
    await finishRequests();
    assert.equal(page.polledId, orderId);
    const refreshed = openPage(axios, storage);
    refreshed.restorePendingOrder();
    assert.equal(refreshed.polledId, orderId);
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
    page.submitVoucher(42);
    await finishRequests();
    const refreshed = openPage(axios, storage);
    refreshed.restorePendingOrder();
    await finishRequests();
    assert.equal(refreshed.canResubmit, true);
    assert.equal(posts, 1);
    refreshed.submitVoucher(42);
    await finishRequests();
    assert.equal(posts, 2);
    assert.equal(refreshed.polledId, "625000000000000002");
});
