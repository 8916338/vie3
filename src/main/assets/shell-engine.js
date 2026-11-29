/*
 * 闪电球壳内置引擎（shell-engine.js）
 *
 * 这是浏览器壳的原生能力在网页里的"手和脚"：由壳在页面加载时自动注入，
 * 不再以用户插件形态存在。职责只有三类，全部围绕"壳要网页配合的最低限度"：
 *
 *   1. 视频探测：把页面里 video 的位置和状态报给壳，全屏按钮、原地接管
 *      由壳用原生控件完成 —— 网页里不再画任何按钮；
 *   2. 播放交接：壳播放器开播前把网页这路停住带走进度；壳退出时还回进度。
 *      互锁开关也在（壳占用期间网页想播会被摁停）；
 *   3. 钉住浮块的行为判定：不猜它是什么，滚动前后屏幕坐标几乎没动的就是钉住；
 *      贴视口顶部/底部 + 非导航豁免的，按本站模式处理（隐藏 / 塞回）。
 *      具体动作由壳的「拦截管理 → 浮块管理」发起，引擎只执行。
 *
 * 与壳的约定（ABI）：
 *   壳 → 网页：__shProbe() / __shPause() / __shResumeAt(ms) / __shState()
 *              __shLock(on) / __shFloat(op, id)
 *   网页 → 壳：无主动回调（探测靠壳轮询，事件全部由壳的定时器驱动）
 */
(function () {
    'use strict';
    if (window.__shEngine) return;
    window.__shEngine = true;

    /* ================= 一、小工具 ================= */

    function viewport() {
        return {
            w: window.innerWidth || 400,
            h: window.innerHeight || 800
        };
    }

    function hostKey() {
        try {
            return location.host || 'x';
        } catch (e) {
            return 'x';
        }
    }

    /* ================= 二、视频探测 =================
     * 只收集，不画 UI。壳拿到坐标后用原生按钮叠加。
     * 选择规则：面积最大的可见 video 当主视频。 */

    function pickMainVideo() {
        var best = null, bestArea = 0;
        var list;
        try {
            list = document.querySelectorAll('video');
        } catch (e) {
            return null;
        }
        for (var i = 0; i < list.length; i++) {
            var v = list[i];
            var r;
            try {
                r = v.getBoundingClientRect();
            } catch (e2) {
                continue;
            }
            if (r.width < 80 || r.height < 45) continue;
            if (r.bottom < 0 || r.top > viewport().h) continue;
            var area = r.width * r.height;
            if (area > bestArea) {
                bestArea = area;
                best = v;
            }
        }
        return best;
    }

    function rectJson(v) {
        try {
            var r = v.getBoundingClientRect();
            return {
                x: Math.round(r.left), y: Math.round(r.top),
                w: Math.round(r.width), h: Math.round(r.height)
            };
        } catch (e) {
            return { x: 0, y: 0, w: 0, h: 0 };
        }
    }

    function stateOf(v) {
        if (!v) return { playing: false, url: '', time: 0, dur: 0 };
        return {
            playing: !v.paused,
            url: String(v.currentSrc || v.src || ''),
            time: Number(v.currentTime) || 0,
            dur: Number(v.duration) || 0
        };
    }

    /** 壳的心跳查询：主视频坐标 + 状态，一次拿全 */
    window.__shProbe = function () {
        try {
            var v = pickMainVideo();
            var st = stateOf(v);
            var box = v ? rectJson(v) : { x: 0, y: 0, w: 0, h: 0 };
            return {
                ok: 1,
                has: !!v,
                playing: st.playing,
                src: st.url,
                time: st.time,
                dur: st.dur,
                box: box
            };
        } catch (e) {
            return { ok: 0, has: false, err: String(e) };
        }
    };

    window.__shState = function () {
        try {
            return stateOf(pickMainVideo());
        } catch (e) {
            return { playing: false, url: '', time: 0, dur: 0 };
        }
    };

    /* ================= 三、播放交接与互锁 ================= */

    var locked = false;

    window.__shPause = function () {
        var v = pickMainVideo();
        var st = stateOf(v);
        try {
            if (v && !v.paused) v.pause();
        } catch (x) {
        }
        // 页面上可能还有别的在播（后台预览、小窗），一并停掉
        var all;
        try {
            all = document.querySelectorAll('video,audio');
        } catch (e) {
            all = [];
        }
        for (var i = 0; i < all.length; i++) {
            try {
                if (!all[i].paused) all[i].pause();
            } catch (x2) {
            }
        }
        return st;
    };

    window.__shResumeAt = function (ms) {
        var v = pickMainVideo();
        try {
            var t = Number(ms);
            if (v && isFinite(t) && t > 0.5) v.currentTime = t;
            if (v) {
                var p = v.play();
                if (p && p.catch) p.catch(function () {
                });
            }
            return stateOf(v);
        } catch (e) {
            return { playing: false, url: '', time: 0, dur: 0 };
        }
    };

    window.__shLock = function (on) {
        if (typeof on === 'undefined') return { ok: 1, locked: locked };
        locked = !!on;
        if (locked) {
            var all;
            try {
                all = document.querySelectorAll('video,audio');
            } catch (e) {
                all = [];
            }
            for (var i = 0; i < all.length; i++) {
                try {
                    if (!all[i].paused) all[i].pause();
                } catch (x) {
                }
            }
        }
        return { ok: 1, locked: locked };
    };

    // 互锁的持续面：锁着的时候，网页里谁想 play 都被当场摁停
    // （只在加锁瞬间摁一次的话，站点换个源重新 play 就漏过去了）
    try {
        document.addEventListener('play', function (e) {
            if (!locked) return;
            try {
                if (e && e.target && e.target.pause) e.target.pause();
            } catch (x) {
            }
        }, true);
    } catch (eL) {
    }

    /* ================= 四、钉住浮块：行为判定 =================
     * 不猜语义，测行为：滚动前记坐标，停下后复测，几乎没动 = 钉住。
     * 两票判死；贴视口顶/底 + 整宽矮条多按钮 = 本站导航，豁免。
     * 动作由壳发起（本站模式：拦截=隐藏 / 塞回 / 允许）。 */

    var FB = { list: [], hidden: {}, seq: 0 };
    var pr = { snap: null, t: 0, votes: {}, handled: {} };

    function fbIdOf(el) {
        var id = '';
        try {
            id = el.getAttribute('data-sh-fb-id') || '';
        } catch (e) {
        }
        if (id) return id;
        id = 'b' + (++FB.seq);
        try {
            el.setAttribute('data-sh-fb-id', id);
        } catch (e2) {
        }
        return id;
    }

    function fbProtected(el, r) {
        if (!el || !el.tagName) return true;
        var tag = String(el.tagName).toLowerCase();
        if (tag === 'video' || tag === 'audio' || tag === 'html' || tag === 'body') return true;
        try {
            if (el.hasAttribute('data-sh-ui') || el.hasAttribute('data-sh-fb-rebased')) return true;
        } catch (e) {
        }
        var vp = viewport();
        if (r.width * r.height > vp.w * vp.h * 0.6) return true;
        return false;
    }

    /** 本站导航豁免：贴顶/底、整宽、矮条、多个可点项 */
    function fbNavLike(el, r) {
        var vw = viewport().w;
        if (r.width < vw * 0.8 || r.height > 84) return false;
        try {
            return el.querySelectorAll('a,button,[role=button],input,li').length >= 3;
        } catch (e) {
            return false;
        }
    }

    function fbMode() {
        try {
            return localStorage.getItem('__sh_fb_' + hostKey()) || '';
        } catch (e) {
            return '';
        }
    }

    function fbSetMode(m) {
        try {
            if (m) localStorage.setItem('__sh_fb_' + hostKey(), m);
            else localStorage.removeItem('__sh_fb_' + hostKey());
        } catch (e) {
        }
    }

    /** 代际戳：壳每次改「始终」档都会递增 window.__shEpoch。
     *  本站记忆存在各站点自己的 localStorage（互相隔离、壳够不到），
     *  靠这个戳让每个站点在下一次注入时自行清掉旧的本 stands 档，
     *  这样「始终」档才能解除所有站点的记忆、真正全局统一。 */
    function fbSyncEpoch() {
        try {
            var ep = window.__shEpoch;
            if (typeof ep !== 'number') return;
            var key = '__sh_fb_epoch';
            var old = 0;
            try {
                old = parseInt(localStorage.getItem(key) || '0', 10) || 0;
            } catch (e2) {
            }
            if (old !== ep) {
                // 戳变了：清本站档，写入新戳
                try { localStorage.removeItem('__sh_fb_' + hostKey()); } catch (e3) {}
                try { localStorage.setItem(key, String(ep)); } catch (e4) {}
            }
        } catch (e) {
        }
    }

    /** 全局档：壳注入时带进来的 window.__shGlobal（block/allow/rebase/pierce）。
     *  优先级：本站明确设置 > 全局档 > 默认行为判定。 */
    function fbGlobal() {
        try {
            return window.__shGlobal || '';
        } catch (e) {
            return '';
        }
    }

    function fbEffective() {
        return fbMode() || fbGlobal();
    }

    function fbLabel(el) {
        var txt = '';
        try {
            txt = (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 14);
        } catch (e) {
        }
        return (txt || String(el.tagName || 'div').toLowerCase()).slice(0, 16);
    }

    /** 特征扫描兜底：fixed/sticky 优先，absolute 贴边次之（页面还没滚动时的候选来源） */
    function fbScan() {
        var vp = viewport();
        var out = [];
        var all;
        try {
            all = document.body ? document.body.querySelectorAll('*') : [];
        } catch (e) {
            FB.list = out;
            return out;
        }
        for (var i = 0; i < all.length && out.length < 24; i++) {
            var el = all[i];
            var r;
            try {
                r = el.getBoundingClientRect();
            } catch (e2) {
                continue;
            }
            if (r.width < 28 || r.height < 28) continue;
            if (r.width > vp.w * 0.85 && r.height > vp.h * 0.5) continue;
            if (r.bottom < 0 || r.top > vp.h) continue;
            if (fbProtected(el, r)) continue;
            var pos = '';
            try {
                pos = (window.getComputedStyle ? getComputedStyle(el) : el.style || {}).position || '';
            } catch (e3) {
            }
            var floating = pos === 'fixed' || pos === 'sticky';
            if (!floating && pos === 'absolute') {
                floating = r.left < vp.w * 0.25 || r.right > vp.w * 0.75
                    || r.top < vp.h * 0.18 || r.bottom > vp.h * 0.82;
            }
            if (!floating) continue;
            if (pos === 'fixed' && (r.top < vp.h * 0.12 || r.bottom > vp.h * 0.88) && fbNavLike(el, r)) {
                continue;
            }
            var z = 0;
            try {
                z = parseInt(getComputedStyle(el).zIndex, 10) || 0;
            } catch (e4) {
            }
            if (pos !== 'fixed' && z < 10) continue;
            var item = {
                id: fbIdOf(el), el: el, w: Math.round(r.width), h: Math.round(r.height),
                label: fbLabel(el), hidden: !!FB.hidden[fbIdOf(el)]
            };
            out.push(item);
        }
        FB.list = out;
        return out;
    }

    /** 直接对元素隐藏（行为判定用）：不走 FB.list，钉住的元素哪怕没写
     *  z-index、被 fbScan 的候选门槛挡掉，判死之后照样能藏 */
    function fbHideEl(el) {
        if (!el) return false;
        var id = fbIdOf(el);
        if (FB.hidden[id]) return true;
        var r = null;
        try {
            r = el.getBoundingClientRect();
        } catch (e) {
        }
        try {
            FB.hidden[id] = {
                el: el, prev: el.getAttribute('style'), label: fbLabel(el), kind: 'hide',
                w: r ? Math.round(r.width) : 0, h: r ? Math.round(r.height) : 0
            };
            el.setAttribute('data-sh-fb-hidden', '1');
            el.style.setProperty('display', 'none', 'important');
            el.style.setProperty('visibility', 'hidden', 'important');
            return true;
        } catch (e2) {
            delete FB.hidden[id];
            return false;
        }
    }

    /** 直接对元素塞回（行为判定用） */
    function fbRebaseEl(el) {
        if (!el) return false;
        var body = document.body;
        if (!body || el === body || el.parentNode === body
            && el.getAttribute('data-sh-fb-rebased')) return false;
        try {
            var r = el.getBoundingClientRect();
            var sy = window.scrollY || window.pageYOffset || 0;
            var id = fbIdOf(el);
            if (FB.hidden[id]) fbShowOne(id);
            el.setAttribute('data-sh-fb-rebased', '1');
            body.appendChild(el);
            el.style.setProperty('position', 'absolute', 'important');
            el.style.setProperty('top', Math.max(0, Math.round(r.top + sy)) + 'px', 'important');
            el.style.setProperty('left', Math.max(0, Math.round(r.left)) + 'px', 'important');
            el.style.setProperty('right', 'auto', 'important');
            el.style.setProperty('bottom', 'auto', 'important');
            return true;
        } catch (e) {
            return false;
        }
    }

    /** 直接对元素穿透（第四档处置）：层级抬升。
     *  用户拍板的方案（替代旧的 pointer-events:none）：
     *  浮块压到 z=0，body 下的主内容层（滑动层/正文容器）整体提到最上层 ——
     *  网页内容显示在浮块图片上方，点击、滑动全落在内容层，图片看不见也点不到。
     *  布局可能因此难看一点，用户已明确「丑陋也无妨」。 */
    function fbPierceEl(el) {
        if (!el) return false;
        var id = fbIdOf(el);
        if (FB.hidden[id]) return true;
        var r = null;
        try {
            r = el.getBoundingClientRect();
        } catch (e) {
        }
        try {
            FB.hidden[id] = {
                el: el, prev: el.getAttribute('style'),
                label: fbLabel(el), kind: 'pierce',
                w: r ? Math.round(r.width) : 0, h: r ? Math.round(r.height) : 0,
                lifts: []
            };
            el.setAttribute('data-sh-fb-pierced', '1');
            // ① 浮块压到最底
            el.style.setProperty('z-index', '0', 'important');
            // ② body 直接子元素逐层抬到最上（内容层盖住浮块）
            var lifts = [];
            var kids = document.body ? document.body.children : [];
            for (var i = 0; i < kids.length; i++) {
                var k = kids[i];
                if (!k || k === el) continue;
                var tag = String(k.tagName || '').toLowerCase();
                if (tag === 'script' || tag === 'style' || tag === 'link'
                    || tag === 'noscript' || tag === 'br') continue;
                try {
                    if (k.hasAttribute('data-sh-ui')) continue;   // 壳自己的 UI 不动
                } catch (e2) {
                }
                // 浮块的祖先（抬了=把浮块也抬上去）和后代都跳过
                try {
                    if (k.contains(el)) continue;
                } catch (e3) {
                }
                try {
                    if (el.contains(k)) continue;
                } catch (e4) {
                }
                var prevZ = null;
                try {
                    prevZ = k.getAttribute('style');
                    if (window.getComputedStyle
                        && getComputedStyle(k).position === 'static') {
                        k.style.setProperty('position', 'relative', 'important');
                    }
                    k.style.setProperty('z-index', '2147483600', 'important');
                    lifts.push({ el: k, prev: prevZ });
                } catch (e5) {
                }
            }
            if (FB.hidden[id]) FB.hidden[id].lifts = lifts;
            return true;
        } catch (e2) {
            delete FB.hidden[id];
            return false;
        }
    }

    function fbHideOne(id) {
        var hit = null;
        for (var i = 0; i < FB.list.length; i++) {
            if (FB.list[i].id === id) {
                hit = FB.list[i];
                break;
            }
        }
        return hit ? fbHideEl(hit.el) : false;
    }

    function fbShowOne(id) {
        var h = FB.hidden[id];
        if (!h) return false;
        // 穿透档抬起过的内容层一并还原（先还原内容层，再还原浮块自己）
        if (h.lifts) {
            for (var li = 0; li < h.lifts.length; li++) {
                var L = h.lifts[li];
                try {
                    if (L.prev === null || typeof L.prev === 'undefined'
                        || String(L.prev).trim() === '') {
                        L.el.removeAttribute('style');
                    } else {
                        L.el.setAttribute('style', L.prev);
                    }
                } catch (eL) {
                }
            }
        }
        try {
            if (h.prev === null || typeof h.prev === 'undefined'
                || String(h.prev).trim() === '') {
                h.el.removeAttribute('style');
                // style 属性本来就空：把藏匿/穿透用的一次性属性也撤干净
                h.el.style.removeProperty('display');
                h.el.style.removeProperty('visibility');
                h.el.style.removeProperty('pointer-events');
                h.el.style.removeProperty('opacity');
                h.el.style.removeProperty('z-index');
            } else {
                h.el.setAttribute('style', h.prev);
            }
            h.el.removeAttribute('data-sh-fb-hidden');
            h.el.removeAttribute('data-sh-fb-pierced');
        } catch (e) {
        }
        delete FB.hidden[id];
        return true;
    }

    /** 塞回：钉住的模块挪回 body，视觉位置不变、改成跟着页面滚动 */
    function fbRebaseOne(id) {
        var hit = null;
        for (var i = 0; i < FB.list.length; i++) {
            if (FB.list[i].id === id) {
                hit = FB.list[i];
                break;
            }
        }
        return hit ? fbRebaseEl(hit.el) : false;
    }

    function fbReport() {
        var items = [];
        var np = 0;
        for (var i = 0; i < FB.list.length; i++) {
            var c = FB.list[i];
            var h = FB.hidden[c.id];
            if (h && h.kind === 'pierce') np++;
            items.push({
                id: c.id, label: c.label || '浮块',
                hidden: !!h, pierced: !!(h && h.kind === 'pierce'),
                rebased: false,
                w: c.w, h: c.h
            });
        }
        var nh = 0, k;
        for (k in FB.hidden) {
            if (Object.prototype.hasOwnProperty.call(FB.hidden, k)) nh++;
        }
        return { ok: 1, n: items.length, hidden: nh, pierced: np, items: items,
                 mode: fbMode(), global: fbGlobal() };
    }

    /** 壳的浮块管理入口 */
    window.__shFloat = function (op, id) {
        try {
            op = String(op || 'scan');
            if (op === 'scan') {
                fbScan();
                return fbReport();
            }
            if (op === 'hide') {
                fbScan();
                fbHideOne(String(id || ''));
                fbScan();
                return fbReport();
            }
            if (op === 'show') {
                fbShowOne(String(id || ''));
                fbScan();
                return fbReport();
            }
            if (op === 'hideAll') {
                fbScan();
                for (var i = 0; i < FB.list.length; i++) fbHideOne(FB.list[i].id);
                fbScan();
                return fbReport();
            }
            if (op === 'showAll') {
                for (var k in FB.hidden) {
                    if (Object.prototype.hasOwnProperty.call(FB.hidden, k)) fbShowOne(k);
                }
                fbScan();
                return fbReport();
            }
            if (op === 'rebase') {
                fbScan();
                fbRebaseOne(String(id || ''));
                fbScan();
                return fbReport();
            }
            if (op === 'pierce') {
                fbScan();
                fbPierceEl(document.querySelector('[data-sh-fb-id="' + String(id || '') + '"]'));
                fbScan();
                return fbReport();
            }
            if (op === 'pierceAll') {
                fbScan();
                for (var ip = 0; ip < FB.list.length; ip++) fbPierceEl(FB.list[ip].el);
                fbScan();
                return fbReport();
            }
            if (op === 'rebaseAll') {
                fbScan();
                for (var ir = 0; ir < FB.list.length; ir++) fbRebaseEl(FB.list[ir].el);
                fbScan();
                return fbReport();
            }
            if (op === 'mode') {
                return { ok: 1, mode: fbMode(), global: fbGlobal() };
            }
            if (op === 'autoBlock') {
                fbSetMode('block');
                fbAutoTick();
                fbScan();
                return fbReport();
            }
            if (op === 'autoRebase') {
                fbSetMode('rebase');
                fbAutoTick();
                fbScan();
                return fbReport();
            }
            if (op === 'autoPierce') {
                fbSetMode('pierce');
                fbAutoTick();
                fbScan();
                return fbReport();
            }
            if (op === 'autoAllow') {
                fbSetMode('allow');
                for (var k2 in FB.hidden) {
                    if (Object.prototype.hasOwnProperty.call(FB.hidden, k2)) fbShowOne(k2);
                }
                fbScan();
                return fbReport();
            }
            if (op === 'autoOff') {
                fbSetMode('');
                return fbReport();
            }
            // 始终档：壳把值持久化，这里只改当前页面并立刻生效。
            // 四个「始终」档都要清掉本站记忆（localStorage 的 host 档），
            // 让全局档真正在所有站点统一生效——用户明确要求。
            if (op === 'gBlock' || op === 'gAllow' || op === 'gRebase'
                || op === 'gPierce' || op === 'gOff') {
                fbSetMode('');
                window.__shGlobal = op === 'gBlock' ? 'block'
                    : op === 'gAllow' ? 'allow'
                    : op === 'gRebase' ? 'rebase'
                    : op === 'gPierce' ? 'pierce' : '';
                fbAutoTick();
                fbScan();
                return fbReport();
            }
            fbScan();
            return fbReport();
        } catch (e) {
            return { ok: 0, err: String(e) };
        }
    };

    /** 递进处置（拦截 ⊂ 塞回 ⊂ 穿透，允许单独在调用方恢复）：
     *  · 识别层（FB.list 里有浮块特征的）：一律隐藏，三档相同；
     *  · 钉住层（行为判定两票判死、特征扫描没收的）：
     *      block  → 隐藏
     *      rebase → 塞回（让它跟着页面滚）
     *      pierce → 先塞回，塞回不成功才穿透（pointer-events:none）
     *  点「穿透」时包含前两项：识别的照藏、钉住的先塞回，只有塞回失败的才穿透。 */
    function fbApplyEl(el, mode) {
        if (!el) return false;
        var id = fbIdOf(el);
        var known = false;
        for (var ki = 0; ki < FB.list.length; ki++) {
            if (FB.list[ki].el === el || FB.list[ki].id === id) { known = true; break; }
        }
        if (known) return fbHideEl(el);
        // 默认档（mode 为空）与拦截档一致：判死的直接藏
        if (mode === 'block' || !mode) return fbHideEl(el);
        var ok = fbRebaseEl(el);
        if (!ok && mode === 'pierce') return fbPierceEl(el);
        return ok;
    }

    /** 本站/全局档的周期补刀：按生效档对识别层逐层处置。
     *  钉住层由 fbJudge 在滚动判定里按同一递进处理。 */
    function fbAutoTick() {
        var m = fbEffective();
        if (m === 'allow') {
            for (var k in FB.hidden) {
                if (Object.prototype.hasOwnProperty.call(FB.hidden, k)) fbShowOne(k);
            }
            return;
        }
        if (!m) return;
        fbScan();
        for (var i = 0; i < FB.list.length; i++) fbApplyEl(FB.list[i].el, m);
    }

    /* ---- 滚动行为判定：主判据 ---- */

    function fbSnapshot() {
        var vp = viewport();
        var out = [];
        var all;
        try {
            all = document.body ? document.body.querySelectorAll('*') : [];
        } catch (e) {
            return out;
        }
        for (var i = 0; i < all.length && out.length < 160; i++) {
            var el = all[i];
            var r;
            try {
                r = el.getBoundingClientRect();
            } catch (e2) {
                continue;
            }
            if (r.width < 28 || r.height < 28) continue;
            if (r.bottom < 0 || r.top > vp.h) continue;
            if (fbProtected(el, r)) continue;
            out.push({ el: el, x: Math.round(r.left), y: Math.round(r.top) });
        }
        return out;
    }

    function fbOnScroll() {
        if (fbEffective() === 'allow') return;
        if (!pr.snap) pr.snap = fbSnapshot();
        clearTimeout(pr.t);
        pr.t = setTimeout(fbJudge, 300);
    }

    function fbJudge() {
        var snap = pr.snap;
        pr.snap = null;
        if (!snap || !snap.length) return;
        var vp = viewport();
        var m = fbEffective();
        for (var i = 0; i < snap.length; i++) {
            var it = snap[i], el = it.el;
            if (!el || !el.isConnected) continue;
            var r;
            try {
                r = el.getBoundingClientRect();
            } catch (e) {
                continue;
            }
            if (r.bottom < 0 || r.top > vp.h) continue;
            if (Math.abs(r.top - it.y) > 10 || Math.abs(r.left - it.x) > 10) continue;
            if (!(r.top < vp.h * 0.12 || r.bottom > vp.h * 0.88)) continue;
            if (fbNavLike(el, r)) continue;
            var id = fbIdOf(el);
            pr.votes[id] = (pr.votes[id] || 0) + 1;
            if (pr.votes[id] >= 2 && !FB.hidden[id] && !pr.handled[id]) {
                pr.handled[id] = 1;
                // 直接对元素动手：钉住的元素可能没写 z-index，fbScan 未必收它
                // 递进：拦截=隐藏 / 塞回=塞回 / 穿透=塞回失败才穿透
                fbApplyEl(el, m);
            }
        }
    }

    try {
        window.addEventListener('scroll', fbOnScroll, { capture: true, passive: true });
    } catch (eS) {
    }

    /* ================= 五、启动 ================= */

    try {
        fbSyncEpoch();
        fbAutoTick();
        setInterval(fbAutoTick, 1500);
    } catch (e) {
    }
})();
