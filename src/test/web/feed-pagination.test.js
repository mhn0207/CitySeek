const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const html = fs.readFileSync(path.join(__dirname, "../../../web/info.html"), "utf8");
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
const tick = () => new Promise(resolve => setImmediate(resolve));
const bottom = { target: { scrollTop: 600, offsetHeight: 400, scrollHeight: 1000 } };

function loadFeed() {
    const requests = [];
    const errors = [];
    let app;
    vm.runInNewContext(script, {
        Vue: function (options) {
            app = Object.assign(options.data, options.methods, { $message: { error: e => errors.push(e) } });
        },
        axios: {
            get(url, { params }) {
                assert.equal(url, "/blog/of/follow");
                return new Promise((resolve, reject) => requests.push({ params, resolve, reject }));
            }
        }
    });
    return { app, requests, errors };
}

function page(ids, minTime, offset, hasMore) {
    return { data: { list: ids.map(id => ({ id, images: "test.jpg" })), minTime, offset, hasMore } };
}

test("repeated bottom events share one request and the final page stays final", async () => {
    const { app, requests } = loadFeed();
    app.handleClick({ name: "4" });
    requests[0].resolve(page([5, 4], 100, 2, true));
    await tick();
    app.onScroll(bottom);
    app.onScroll(bottom);
    assert.equal(requests.length, 2);
    assert.equal(requests[1].params.lastId, 100);
    assert.equal(requests[1].params.offset, 2);
    requests[1].resolve(page([3], 100, 3, false));
    await tick();
    app.onScroll(bottom);
    assert.equal(requests.length, 2);
    assert.deepEqual(Array.from(app.blogs2, b => b.id), [5, 4, 3]);
});

test("a refresh supersedes pending pages even if the older request finishes last", async () => {
    const { app, requests } = loadFeed();
    app.queryBlogsOfFollow(true);
    requests[0].resolve(page([1], 100, 1, true));
    await tick();
    const oldPage = app.queryBlogsOfFollow();
    const refresh = app.queryBlogsOfFollow(true);
    requests[2].resolve(page([9], 200, 1, false));
    await refresh;
    requests[1].resolve(page([2], 99, 1, true));
    await oldPage;
    assert.deepEqual(Array.from(app.blogs2, b => b.id), [9]);
    assert.equal(app.params.minTime, 200);
    assert.equal(app.feedHasMore, false);
});

test("overlapping pages advance the server cursor, display each note once and reset on refresh", async () => {
    const { app, requests } = loadFeed();
    const first = app.queryBlogsOfFollow(true);
    requests[0].resolve(page([5, 4], 100, 2, true));
    await first;

    const next = app.queryBlogsOfFollow();
    requests[1].resolve(page([5, 4], 100, 4, true));
    await tick();
    assert.equal(requests[2].params.lastId, 100);
    assert.equal(requests[2].params.offset, 4);
    requests[2].resolve(page([4, 3], 100, 6, false));
    await next;
    assert.deepEqual(Array.from(app.blogs2, b => b.id), [5, 4, 3]);
    assert.equal(app.params.offset, 6);
    assert.equal(app.feedHasMore, false);

    const refresh = app.queryBlogsOfFollow(true);
    assert.equal(requests[3].params.offset, 0);
    requests[3].resolve(page([6, 5], 100, 2, true));
    await refresh;
    assert.deepEqual(Array.from(app.blogs2, b => b.id), [6, 5]);
});

test("an empty visible page advances, retries a failed next page and honors a legacy empty response", async () => {
    const { app, requests, errors } = loadFeed();
    const pending = app.queryBlogsOfFollow(true);
    requests[0].resolve(page([], 100, 2, true));
    await tick();
    assert.equal(requests[1].params.offset, 2);
    requests[1].reject("connection lost");
    await pending;
    assert.deepEqual(errors, ["connection lost"]);
    const retry = app.queryBlogsOfFollow();
    assert.equal(requests[2].params.lastId, 100);
    assert.equal(requests[2].params.offset, 2);
    requests[2].resolve(page([3], 100, 3));
    await retry;
    const end = app.queryBlogsOfFollow();
    requests[3].resolve(page([], 100, 0));
    await end;
    app.onScroll(bottom);
    assert.equal(requests.length, 4);
    assert.deepEqual(Array.from(app.blogs2, b => b.id), [3]);
});
