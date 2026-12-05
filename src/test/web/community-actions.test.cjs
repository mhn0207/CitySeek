const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

function openPage(filename, axios, data = {}) {
    const html = fs.readFileSync(path.join(__dirname, "../../../web", filename), "utf8");
    let page;
    const messages = [];
    vm.runInNewContext(html.match(/<script>\s*([\s\S]*?)<\/script>/)[1], {
        util: {}, axios,
        Vue: function (options) {
            page = Object.assign(typeof options.data === "function" ? options.data() : options.data, options.methods, {
                $message: {
                    error: message => messages.push(["error", message]),
                    warning: message => messages.push(["warning", message]),
                    success: message => messages.push(["success", message])
                }
            }, data);
        }
    });
    return {page, messages};
}

for (const completionOrder of [["A", "B"], ["B", "A"]]) {
    test(`draft images stay in sync when ${completionOrder.join(" then ")} finish deleting`, async () => {
        const requests = new Map();
        const {page, messages} = openPage("blog-edit.html", {
            delete(url, {params}) {
                assert.equal(url, "/upload/blog");
                assert.equal(requests.has(params.name), false);
                return new Promise(resolve => requests.set(params.name, resolve));
            },
            post() { assert.fail("publishing should wait for image deletion"); }
        }, {fileList: ["A", "B", "C"]});
        const pending = {A: page.deletePic("A"), B: page.deletePic("B")};
        page.deletePic("A");
        page.submitBlog();
        assert.equal(messages[0][0], "warning");
        assert.deepEqual([...requests.keys()], ["A", "B"]);

        for (const image of completionOrder) {
            requests.get(image)();
            await pending[image];
        }
        assert.deepEqual(Array.from(page.fileList), ["C"]);
        assert.equal(page.deletingImages.length, 0);
    });
}

test("failed image deletion leaves the file and permits retry", async () => {
    let calls = 0;
    const {page, messages} = openPage("blog-edit.html", {
        async delete() { if (++calls === 1) throw "delete failed"; }
    }, {fileList: ["A"]});
    await page.deletePic("A");
    assert.deepEqual(Array.from(page.fileList), ["A"]);
    assert.deepEqual(messages, [["error", "delete failed"]]);
    await page.deletePic("A");
    assert.equal(page.fileList.length, 0);
});

for (const file of ["blog-detail.html", "other-info.html"]) {
    test(`${file} ignores extra follow clicks and stale relationship reads`, async () => {
        const writes = [];
        let read;
        const {page, messages} = openPage(file, {
            get(url) {
                assert.equal(url, "/follow/or/not/42");
                return new Promise(resolve => { read = resolve; });
            },
            put(url) { return new Promise((resolve, reject) => writes.push({url, resolve, reject})); }
        }, {blog: {userId: 42}, user: {id: 42}});

        const stale = page.isFollowed();
        const follow = page.follow();
        page.follow();
        assert.equal(page.followSaving, true);
        assert.deepEqual(writes.map(x => x.url), ["/follow/42/true"]);
        writes[0].resolve();
        await follow;
        read({data: false});
        await stale;
        assert.equal(page.followed, true);

        const failed = page.follow();
        writes[1].reject("request failed");
        await failed;
        assert.equal(page.followed, true);
        assert.equal(page.followSaving, false);

        const unfollow = page.follow();
        writes[2].resolve();
        await unfollow;
        assert.deepEqual(writes.map(x => x.url), ["/follow/42/true", "/follow/42/false", "/follow/42/false"]);
        assert.equal(page.followed, false);
        assert.deepEqual(messages.map(message => message[0]), ["success", "error", "success"]);
    });
}
