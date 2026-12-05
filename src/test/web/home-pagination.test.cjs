const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const html = fs.readFileSync(path.join(__dirname, "../../../web/index.html"), "utf8");
const bottom = {target: {scrollTop: 600, clientHeight: 400, scrollHeight: 1000}};

function home() {
    const requests = [], errors = [];
    let app;
    vm.runInNewContext(html.match(/<script>\s*([\s\S]*?)<\/script>/)[1], {
        Vue: function (options) {
            app = Object.assign(options.data, options.methods, {$message: {error: error => errors.push(error)}});
        },
        axios: {
            get(url, {params}) {
                assert.equal(url, "/blog/hot");
                return new Promise((resolve, reject) => requests.push({page: params.current, resolve, reject}));
            }
        }
    });
    return {app, requests, errors};
}

function notes(first, size) {
    return Array.from({length: size}, (_, i) => ({id: first + i, images: "first.png,second.png"}));
}

test("the exact scroll bottom requests the next page once and a short page ends pagination", async () => {
    const {app, requests} = home();
    const first = app.queryHotBlogsScroll();
    requests[0].resolve({data: notes(1, 10)});
    await first;
    app.onScroll({target: {...bottom.target, scrollTop: 590}});
    assert.deepEqual(requests.map(request => request.page), [1]);

    const second = app.onScroll(bottom);
    app.onScroll(bottom);
    app.queryHotBlogsScroll();
    assert.deepEqual(requests.map(request => request.page), [1, 2]);
    requests[1].resolve({data: notes(11, 3)});
    await second;
    assert.equal(app.blogs.length, 13);
    assert.equal(app.blogs[0].img, "first.png");
    assert.equal(app.hotBlogsExhausted, true);
    app.onScroll(bottom);
    assert.equal(requests.length, 2);
});

test("failed requests retry the same page and overlapping ranks display each note once", async () => {
    const {app, requests, errors} = home();
    const first = app.queryHotBlogsScroll();
    requests[0].resolve({data: notes(1, 10)});
    await first;

    const failed = app.onScroll(bottom);
    requests[1].reject("network error");
    await failed;
    assert.equal(app.current, 2);
    assert.equal(app.hotBlogsLoading, false);
    assert.deepEqual(errors, ["network error"]);

    const retry = app.queryHotBlogsScroll();
    assert.deepEqual(requests.map(request => request.page), [1, 2, 2]);
    requests[2].resolve({data: notes(10, 2)});
    await retry;
    assert.deepEqual(Array.from(app.blogs, note => note.id), notes(1, 11).map(note => note.id));
    assert.match(html, /<button v-if="!hotBlogsExhausted"[\s\S]*?@click="queryHotBlogsScroll"/);
});

test("an empty first page stops further requests", async () => {
    const {app, requests} = home();
    const load = app.queryHotBlogsScroll();
    requests[0].resolve({data: []});
    await load;
    assert.equal(app.blogs.length, 0);
    assert.equal(app.hotBlogsExhausted, true);
    app.onScroll(bottom);
    assert.equal(requests.length, 1);
});
