package com.shanqiu.app;

import android.webkit.WebView;

/**
 * 全屏按钮 · 代码级插件（壳内置，不走插件通道）。
 *
 * ── 1.0.28 方向调整：彻底不用原生全屏 ──────────────────────────────────
 * 用户定调：「完全使用网页代码，不许兜底」。原生 requestFullscreen 一旦成功，
 * video 由 WebView 全屏层接管，触摸事件到不了页面 JS —— 手势永远做不了。
 * 所以点按钮**一律直进伪全屏**，video 留在文档流里，document 捕获阶段
 * 能完整拿到 touch 事件，顺势把全屏态手势做上：
 *
 *   • 横滑        → 拖动进度（跟手只刷 HUD，松手才提交 seek）
 *   • 双击左/右   → ∓10 秒 / ±10 秒
 *   • 亮度/音量   → 用户明确不做
 *
 * ── 与早期版的一处不同 ──────────────────────────────────────────────────
 * 伪全屏时不硬改 video 自己的行内样式（那会跟站点控件抢位置，出现
 * 「控件浮在画面中间」「退出后画面错位」）。改成给 video 的**整屏祖先**
 * 打一个类，由注入的样式表接管：
 *
 *   .__shFsWrap  → position:fixed 铺满、黑底、flex 居中
 *   video        → 撑满 wrap，object-fit:contain
 *
 * 退出只摘掉这个类，站点原来的 class / style 一个字节都没动过。
 */
public final class FullButton {

    /** 注入幂等标记 */
    static final String GUARD = "__shFullBtn";
    /** 伪全屏时打在整屏祖先上的类 */
    static final String WRAP = "__shFsWrap";

    private FullButton() {
    }

    /** 页面开始加载就注入：早于 onPageFinished，DOM 一有 video 就能挂上按钮 */
    public static void inject(WebView w) {
        if (w == null) return;
        try {
            w.evaluateJavascript(wrap(), null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 外层引导：先在本页装一遍，再把同一份脚本往每个**同源** iframe 里塞一遍。
     *
     * 为什么要进子框架：以前只在顶层页装，靠「顶层脚本隔着 contentDocument
     * 去子框架里挂按钮」。可按钮是 position:fixed，在子框架的文档里 fixed 是
     * 相对**那个框架的视口**算的 —— 框架留在页面里多高，按钮就只能在那一小片
     * 里显示，播放器一铺满就找不到按钮，全屏也无从谈起。进框架装就没这问题：
     * 预览态按钮贴视频、全屏时贴框架自己的顶栏。
     *
     * 跨域框架进不去（浏览器不让），那部分仍由顶层脚本的占位按钮兜底。
     */
    static String wrap() {
        return "(function(){var S=" + jsStr(script()) + ";"
                + "function put(w){try{w.eval(S);}catch(e){}}"
                + "put(window);"
                + "var n=0;"
                + "function walk(d,depth){if(!d||depth>4||n>12)return;var fs;"
                + "try{fs=d.querySelectorAll('iframe,frame');}catch(e){return;}"
                + "for(var i=0;i<fs.length;i++){var f=fs[i],cd=null;"
                + "try{cd=f.contentDocument;}catch(e){cd=null;}"
                + "if(cd&&cd.documentElement){n++;put(cd.defaultView);walk(cd,depth+1);}}}"
                + "try{walk(document,0);}catch(e){}"
                + "setTimeout(function(){try{walk(document,0);}catch(e){}},1500);"
                + "})();";
    }

    /** 把任意字符串包成 JS 单行字面量（双引号包，转义反斜杠/引号/换行） */
    static String jsStr(String v) {
        StringBuilder b = new StringBuilder(v.length() + 16);
        b.append('"');
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '\\':
                    b.append("\\\\");
                    break;
                case '"':
                    b.append("\\\"");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    break;
                case '\u2028':
                    b.append("\\u2028");
                    break;
                case '\u2029':
                    b.append("\\u2029");
                    break;
                default:
                    b.append(c);
            }
        }
        b.append('"');
        return b.toString();
    }

    static String script() {
        StringBuilder s = new StringBuilder();
        s.append("(function(){");
        s.append("if(window.__shFullBtn){try{window.__shFullBtnTick&&window.__shFullBtnTick();}catch(e){}return;}");
        s.append("window.__shFullBtn=1;");

        // 图标与层高：int 上限，广告层再高也压不过
        s.append("var Z=2147483000,BTN=32;");
        // 全屏图标：四个直角围出正方形，线色写死纯白（不跟 currentColor 变），常白常亮
        s.append("var ICON=\"<svg width='18' height='18' viewBox='0 0 24 24' fill='none' "
                + "stroke='#ffffff' stroke-width='2.6' stroke-linecap='square' stroke-linejoin='miter'>"
                + "<path d='M3 9V4h5M21 9V4h-5M3 15v5h5M21 15v5h-5'/></svg>\";");
        s.append("var CROSS=\"<svg width='18' height='18' viewBox='0 0 24 24' fill='none' "
                + "stroke='#ffffff' stroke-width='2.6' stroke-linecap='square' stroke-linejoin='miter'>"
                + "<path d='M6 6l12 12M18 6L6 18'/></svg>\";");

        s.append("var tipEl=null,tipTimer=0,pseudo=null,seen=[],curV=null;");

        // ---------------------------------------------------------------- 提示
        s.append("function tip(t){try{");
        s.append("if(!tipEl){tipEl=document.createElement('div');");
        s.append("tipEl.style.cssText='position:fixed;left:50%;bottom:14%;transform:translateX(-50%);"
                + "background:rgba(0,0,0,.78);color:#fff;font-size:13px;line-height:1.4;"
                + "padding:7px 14px;border-radius:16px;z-index:'+(Z+9)+';"
                + "pointer-events:none;max-width:76vw;text-align:center;';");
        s.append("(document.body||document.documentElement).appendChild(tipEl);}");
        s.append("tipEl.textContent=t;tipEl.style.display='block';");
        s.append("clearTimeout(tipTimer);");
        s.append("tipTimer=setTimeout(function(){if(tipEl)tipEl.style.display='none';},2600);");
        s.append("}catch(e){}}");

        // ------------------------------------------------------------ 方向判定
        s.append("function ratioOf(v){var w=v.videoWidth||0,h=v.videoHeight||0;");
        s.append("if(w>0&&h>0)return w/h;");
        s.append("var r=v.getBoundingClientRect();return r.height>0?r.width/r.height:1.78;}");
        s.append("function portraitOf(v){return ratioOf(v)<1;}");

        s.append("function lockOrient(p){try{var o=screen.orientation;");
        s.append("if(o&&o.lock){var q=o.lock(p?'portrait':'landscape');");
        s.append("if(q&&q.catch)q.catch(function(){});return;}}catch(e){}");
        s.append("try{if(screen.lockOrientation)screen.lockOrientation(p?'portrait':'landscape');}catch(e){}}");
        s.append("function unlockOrient(){");
        s.append("try{var o=screen.orientation;if(o&&o.unlock)o.unlock();}catch(e){}");
        s.append("try{if(screen.unlockOrientation)screen.unlockOrientation();}catch(e){}}");

        // ------------------------------------------------------------ 伪全屏样式
        s.append("function ensureCss(doc){");
        s.append("if(doc.getElementById('__shFsCss'))return;");
        s.append("var st=doc.createElement('style');st.id='__shFsCss';");
        s.append("st.textContent='.__shFsWrap{position:fixed!important;left:0!important;top:0!important;"
                + "width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;"
                + "border:0!important;transform:none!important;z-index:'+(Z+1)+'!important;"
                + "background:#000!important;display:flex!important;align-items:center!important;"
                + "justify-content:center!important;overflow:hidden!important;}"
                + ".__shFsWrap video{width:100%!important;height:100%!important;"
                + "max-width:none!important;max-height:none!important;"
                + "object-fit:contain!important;background:#000!important;}"
                + "html.__shFsLock,body.__shFsLock{overflow:hidden!important;}';");
        s.append("(doc.head||doc.documentElement).appendChild(st);}");

        // 往上找「已经铺满屏幕」的祖先（含 body），找不到就用 video 的父节点。
        // 以前循环停在 body 之前，视频直接挂在 body 下的站点只能放大父节点，
        // 父节点自己没铺满 → 全屏出来还是半屏，这是「乱的」的常见来源之一。
        s.append("function wrapOf(v){");
        s.append("var par=v.parentElement;if(!par)return v;");
        s.append("var cur=par,fallback=par;");
        s.append("while(cur&&cur.nodeType===1){var r;");
        s.append("try{r=cur.getBoundingClientRect();}catch(e){break;}");
        s.append("if(r.width>=innerWidth*0.85&&r.height>=innerHeight*0.85)return cur;");
        s.append("cur=cur.parentElement;}");
        s.append("return fallback||v;}");

        // ------------------------------------------------------------ 进房铺满（伪全屏）
        // ensureCss 每次进伪全屏都要重新确保：exitPseudo 退出时会把那张样式表删掉，
        // 站点整页重建 head 也会把它冲掉。
        s.append("function enterPseudo(entry){");
        s.append("var v=entry.v,doc=entry.doc,frame=entry.frame;");
        s.append("var st={wrap:null,wrapCls:null,btn:entry.btn,doc:doc,zs:[]};");
        s.append("ensureCss(doc);");
        // 子框架：把整条 frameElement 链铺满（否则只放大 video 还是在小框里）
        s.append("if(frame){");
        s.append("try{frame.setAttribute('allowfullscreen','');");
        s.append("frame.setAttribute('webkitallowfullscreen','');}catch(e){}");
        s.append("var cur=frame,list=[];");
        s.append("while(cur){list.push(cur);try{var win=cur.ownerDocument.defaultView;");
        s.append("cur=win?win.frameElement:null;}catch(e){cur=null;}}");
        s.append("for(var i=0;i<list.length;i++){var f=list[i];");
        s.append("st.zs.push({el:f,cls:f.getAttribute('class'),sst:f.getAttribute('style')});");
        s.append("try{f.classList.add('__shFsWrap');}catch(e){}");
        s.append("try{f.style.zIndex=String(Z+i);}catch(e){}}");
        s.append("}");
        // 主文档：给整屏祖先打类，**不改 video 的样式**
        s.append("var w=wrapOf(v);");
        s.append("st.wrap=w;st.wrapCls=w.getAttribute('class');");
        s.append("try{w.classList.add('__shFsWrap');}catch(e){}");
        s.append("try{if(document.documentElement.classList)document.documentElement.classList.add('__shFsLock');");
        s.append("if(document.body&&document.body.classList)document.body.classList.add('__shFsLock');}catch(e){}");
        s.append("pseudo=st;curV=v;bindGest(doc);");
        s.append("if(entry.btn)entry.btn.innerHTML=CROSS;");
        s.append("lockOrient(portraitOf(v));");
        s.append("tip((portraitOf(v)?'竖屏':'横屏')+'视频 · 已铺满（横滑快进 / 双击±10秒）');");
        s.append("}");

        // ------------------------------------------------------------ 退出
        s.append("function exitPseudo(){");
        s.append("if(!pseudo)return;var s=pseudo;pseudo=null;");
        s.append("if(s.btn)s.btn.innerHTML=ICON;");
        s.append("if(s.wrap){try{s.wrap.classList.remove('__shFsWrap');}catch(e){}");
        s.append("try{if(s.wrapCls===null)s.wrap.removeAttribute('class');");
        s.append("else s.wrap.setAttribute('class',s.wrapCls);}catch(e){}}");
        s.append("if(s.zs){for(var i=0;i<s.zs.length;i++){var it=s.zs[i];");
        s.append("try{it.el.classList.remove('__shFsWrap');}catch(e){}");
        s.append("try{if(it.sst===null)it.el.removeAttribute('style');else it.el.setAttribute('style',it.sst);}catch(e){}}}");
        s.append("try{if(document.documentElement.classList)document.documentElement.classList.remove('__shFsLock');");
        s.append("if(document.body&&document.body.classList)document.body.classList.remove('__shFsLock');}catch(e){}");
        s.append("unbindGest(s.doc);hideHud();gest=null;curV=null;");
        s.append("unlockOrient();}");

        // ============================================================ 全屏态手势
        // 只做进度（用户定调：亮度/音量不做）。三条硬规矩：
        //  ① 松手才提交 seek —— 跟手时每帧设 currentTime 会把 MSE buffer 打爆；
        //  ② 方向判定有死区（14px），|dx|>|dy|*1.2 才算横滑，歪一点不误触；
        //  ③ seek 范围按 seekable 集合 clamp —— 直播流的 duration 不可信。
        s.append("var gest=null,lastTap=0,lastTapX=0,hudHideT=0;");

        // 自己画的 UI 不当手势起点
        s.append("function uiHit(n){try{while(n&&n.nodeType===1){");
        s.append("if(n.getAttribute&&(n.getAttribute('data-vie-ui')||n.getAttribute('data-vie-fs')))return true;");
        s.append("n=n.parentNode;}}catch(e){}return false;}");

        // 时间区间：seekable 是集合不是全长，直播只有 [now-30s, now]
        s.append("function clampT(v,t){");
        s.append("try{var sk=v.seekable;if(sk&&sk.length){");
        s.append("var lo=sk.start(0),hi=sk.end(sk.length-1);");
        s.append("if(hi-lo<1)return lo;");
        s.append("if(t<lo)t=lo;if(t>hi-0.4)t=hi-0.4;return t;}}catch(e){}");
        s.append("var d=0;try{d=v.duration||0;}catch(e2){}");
        s.append("if(d>0&&t>d-0.4)t=d-0.4;if(t<0)t=0;return t;}");

        s.append("function fmtT(t){t=Math.max(0,Math.floor(t||0));");
        s.append("function p(n){return(n<10?'0':'')+n;}");
        s.append("var h=Math.floor(t/3600),m=Math.floor(t%3600/60),sec=t%60;");
        s.append("return(h>0?h+':'+p(m):String(m))+':'+p(sec);}");

        // ------------------------------------------------------------ HUD
        s.append("var hud=null,hudBar=null,hudTxt=null;");
        s.append("function ensureHud(doc){");
        s.append("if(hud&&hud.isConnected)return hud;");
        s.append("try{if(hud&&hud.parentNode)hud.parentNode.removeChild(hud);}catch(e0){}");
        s.append("hud=doc.createElement('div');hud.setAttribute('data-vie-ui','1');");
        s.append("hud.style.cssText='position:fixed;left:50%;bottom:9%;transform:translateX(-50%);"
                + "background:rgba(0,0,0,.74);border-radius:12px;padding:9px 14px;"
                + "z-index:'+(Z+8)+';pointer-events:none;display:none;min-width:46vw;max-width:80vw;';");
        s.append("var bar=doc.createElement('div');");
        s.append("bar.style.cssText='height:4px;background:rgba(255,255,255,.22);border-radius:2px;overflow:hidden;margin-bottom:7px;';");
        s.append("var fill=doc.createElement('div');");
        s.append("fill.style.cssText='height:100%;width:0%;background:#fff;border-radius:2px;transition:width .04s linear;';");
        s.append("bar.appendChild(fill);hud.appendChild(bar);");
        s.append("var txt=doc.createElement('div');");
        s.append("txt.style.cssText='color:#fff;font-size:12px;text-align:center;"
                + "font-family:system-ui,-apple-system,sans-serif;letter-spacing:.4px;';");
        s.append("hud.appendChild(txt);");
        s.append("(doc.body||doc.documentElement).appendChild(hud);");
        s.append("hudBar=fill;hudTxt=txt;return hud;}");
        s.append("function showHud(v,t){");
        s.append("var doc=pseudo&&pseudo.doc?pseudo.doc:document;");
        s.append("try{var h=ensureHud(doc);h.style.display='block';");
        s.append("var d=0;try{d=v.duration||0;}catch(e){}");
        s.append("hudBar.style.width=(d>0?Math.min(100,Math.max(0,t/d*100)):0)+'%';");
        s.append("hudTxt.textContent=fmtT(t)+' / '+fmtT(d);}catch(e){}}");
        s.append("function hideHud(){if(hud)hud.style.display='none';}");
        s.append("function seekBy(v,d){");
        s.append("var t=clampT(v,(v.currentTime||0)+d);");
        s.append("try{v.currentTime=t;}catch(e){}");
        s.append("showHud(v,t);clearTimeout(hudHideT);");
        s.append("hudHideT=setTimeout(hideHud,700);}");

        // ------------------------------------------------------------ 触摸处理
        s.append("function onTS(e){");
        s.append("if(!pseudo||!curV)return;");
        s.append("if(uiHit(e.target)){gest=null;return;}");
        s.append("var t=e.touches&&e.touches[0];if(!t)return;");
        s.append("gest={x0:t.clientX,y0:t.clientY,t0:Date.now(),mode:null,dx:0,dur:0,startT:0,target:0};}");
        s.append("function onTC(){gest=null;hideHud();}");
        s.append("function onTM(e){");
        s.append("if(!gest||!pseudo||!curV)return;");
        s.append("var t=e.touches&&e.touches[0];if(!t)return;");
        s.append("var dx=t.clientX-gest.x0,dy=t.clientY-gest.y0;");
        s.append("if(!gest.mode){");
        s.append("if(Math.abs(dx)<14&&Math.abs(dy)<14)return;");
        s.append("if(Math.abs(dx)>Math.abs(dy)*1.2){");
        // 有时长才接管（直播 / 未给 duration 的直接放手，不抢）
        s.append("var d=0;try{d=curV.duration||0;}catch(e){}");
        s.append("if(!(d>1&&!curV.ended)){gest=null;return;}");
        s.append("gest.mode='seek';gest.dur=d;gest.startT=curV.currentTime||0;");
        s.append("try{e.preventDefault();}catch(e2){}}");
        s.append("else{gest=null;}");
        s.append("return;}");
        s.append("if(gest.mode==='seek'){");
        s.append("try{e.preventDefault();}catch(e2){}");
        s.append("gest.dx=dx;");
        s.append("var w=0;try{w=window.innerWidth||360;}catch(e3){w=360;}");
        s.append("var per=dur2px(gest.dur,w);");
        s.append("gest.target=clampT(curV,gest.startT+dx*per);");
        s.append("showHud(curV,gest.target);}}");
        // 拖满一屏宽 ≈ 拖完整片
        s.append("function dur2px(d,w){return d/Math.max(w,240);}");
        s.append("function onTE(e){");
        s.append("if(!gest||!pseudo)return;");
        s.append("var g=gest;gest=null;");
        s.append("if(g.mode==='seek'){");
        s.append("if(curV){try{curV.currentTime=g.target;}catch(e){}}");
        s.append("if(g.dur>0)tip('已跳到 '+fmtT(g.target)+' / '+fmtT(g.dur));");
        s.append("clearTimeout(hudHideT);hudHideT=setTimeout(hideHud,650);return;}");
        // tap：判双击 → 左 1/3 后退10s、右 1/3 前进10s
        s.append("var t0=e.changedTouches&&e.changedTouches[0];if(!t0)return;");
        s.append("var moved=Math.abs(t0.clientX-g.x0)+Math.abs(t0.clientY-g.y0);");
        s.append("var dt=Date.now()-g.t0;");
        s.append("if(moved>12||dt>350)return;");
        s.append("var now=Date.now();");
        s.append("if(now-lastTap<320&&Math.abs(t0.clientX-lastTapX)<70){");
        s.append("lastTap=0;");
        s.append("var w=0;try{w=window.innerWidth||360;}catch(e2){w=360;}");
        s.append("var side=t0.clientX<w/3?-1:(t0.clientX>w*2/3?1:0);");
        s.append("if(side&&curV)seekBy(curV,side*10);return;}");
        s.append("lastTap=now;lastTapX=t0.clientX;}");

        // 绑定 / 解绑：只在伪全屏期间挂在视频所在文档上，退出即摘
        s.append("function bindGest(doc){try{");
        s.append("doc.addEventListener('touchstart',onTS,{passive:true,capture:true});");
        s.append("doc.addEventListener('touchmove',onTM,{passive:false,capture:true});");
        s.append("doc.addEventListener('touchend',onTE,{passive:false,capture:true});");
        s.append("doc.addEventListener('touchcancel',onTC,{passive:true,capture:true});}catch(e){}}");
        s.append("function unbindGest(doc){if(!doc)return;try{");
        s.append("doc.removeEventListener('touchstart',onTS,{capture:true});");
        s.append("doc.removeEventListener('touchmove',onTM,{capture:true});");
        s.append("doc.removeEventListener('touchend',onTE,{capture:true});");
        s.append("doc.removeEventListener('touchcancel',onTC,{capture:true});}catch(e){}}");

        // ------------------------------------------------------------ 点一下 = 切换
        // 1.0.28：不再尝试原生 requestFullscreen —— 它成功后触摸事件被 WebView
        // 全屏层吃掉，手势做不了；统一走伪全屏，把全屏态完整留在网页里。
        s.append("function toggle(entry){");
        s.append("if(pseudo){exitPseudo();return;}");
        s.append("var v=entry.v;if(!v||!v.isConnected)return;");
        s.append("if(entry.frame){try{entry.frame.setAttribute('allowfullscreen','');");
        s.append("entry.frame.setAttribute('webkitallowfullscreen','');}catch(e){}}");
        s.append("enterPseudo(entry);}");

        // 站点自己触发原生全屏（比如点了它自家按钮）时刷新按钮位置即可
        s.append("function onFsChange(){");
        s.append("for(var i=0;i<seen.length;i++)place(seen[i]);}");
        s.append("try{document.addEventListener('fullscreenchange',onFsChange,true);");
        s.append("document.addEventListener('webkitfullscreenchange',onFsChange,true);}catch(e){}");

        // ------------------------------------------------------------ 按钮
        // 视觉对齐早期那版：32px、9px 圆角、玻璃底、纯白四直角描边、常白常亮。
        // 用户明确说过那版「比较完美」，圆底蓝白那个反倒显廉价。
        s.append("function makeButton(entry){");
        s.append("var doc=entry.doc,btn=entry.v.__shFsBtn;");
        s.append("if(btn&&btn.isConnected){entry.btn=btn;return;}");
        s.append("if(btn&&!btn.isConnected)btn=null;");
        s.append("btn=doc.createElement('div');");
        s.append("btn.setAttribute('data-vie-fs','1');");
        s.append("btn.__shVideo=entry.v;");        // 记归属：视频没了就清按钮，防残影
        s.append("btn.style.cssText='position:fixed;width:32px;height:32px;border-radius:9px;"
                + "background:rgba(0,0,0,.18);color:#fff;border:1px solid rgba(255,255,255,.16);"
                + "box-shadow:0 1px 6px rgba(0,0,0,.25);display:none;align-items:center;"
                + "justify-content:center;opacity:1;z-index:'+(Z+5)+';cursor:pointer;"
                + "pointer-events:auto;-webkit-tap-highlight-color:transparent;"
                + "font-family:system-ui,-apple-system,sans-serif;';");
        s.append("btn.innerHTML=ICON;btn.title='全屏';");
        s.append("btn.addEventListener('click',function(e){");
        s.append("e.preventDefault();e.stopPropagation();toggle(entry);},true);");
        s.append("btn.addEventListener('touchstart',function(e){e.stopPropagation();},true);");
        // 挂到 documentElement 末尾：站点浮块也爱写 int 上限，层级打平时靠 DOM 顺序取胜
        s.append("(doc.documentElement||doc.body).appendChild(btn);");
        s.append("entry.v.__shFsBtn=btn;entry.btn=btn;}");

        // 常驻：只要视频在视野里就一直显示，位置贴画面右上角并 clamp 在画面内
        s.append("function place(entry){");
        s.append("var v=entry.v,btn=entry.btn;if(!btn)return;");
        s.append("if(pseudo){btn.style.display='none';return;}");   // 全屏时由控件自己收，不叠图标
        s.append("var r;try{r=v.getBoundingClientRect();}catch(e){return;}");
        s.append("var ih=9e5;try{ih=v.ownerDocument.defaultView.innerHeight||ih;}catch(e){}");
        s.append("if(!(r.width>=120&&r.height>=70&&r.bottom>0&&r.top<ih)){btn.style.display='none';return;}");
        s.append("btn.style.display='flex';btn.style.opacity='1';");
        s.append("var sz=32,gap=10,left=r.right-sz-gap;");
        s.append("if(left<r.left+2)left=r.left+2;");
        s.append("var top=r.top+gap;");
        s.append("if(top>r.bottom-sz-2)top=Math.max(r.top+2,r.bottom-sz-2);");
        s.append("btn.style.left=Math.round(left)+'px';btn.style.top=Math.round(top)+'px';");
        s.append("btn.style.right='auto';}");

        // 清掉「没主」的按钮：SPA 切页 / 视频节点被删后，fixed 的旧图标会一直留在页面上
        s.append("function cleanup(doc,live){");
        s.append("if(!doc)return;var bs;try{bs=doc.querySelectorAll('[data-vie-fs]');}catch(e){return;}");
        s.append("for(var i=0;i<bs.length;i++){var b=bs[i],own=b.__shVideo,alive=false;");
        s.append("for(var j=0;j<live.length;j++){if(live[j].v===own&&live[j].doc===doc){alive=true;break;}}");
        s.append("if(!alive){try{if(b.parentNode)b.parentNode.removeChild(b);}catch(e2){}}}}");

        // ------------------------------------------------------------ 扫描
        s.append("function scanDoc(doc,frame,out){");
        s.append("var vs;try{vs=doc.querySelectorAll('video');}catch(e){return;}");
        s.append("for(var i=0;i<vs.length;i++){var v=vs[i];");
        s.append("if(v.muted&&v.loop)continue;");   // 背景装饰视频不出按钮
        s.append("out.push({v:v,doc:doc,frame:frame});}");
        s.append("var ifs;try{ifs=doc.querySelectorAll('iframe');}catch(e){return;}");
        s.append("for(var j=0;j<ifs.length;j++){var f=ifs[j];");
        s.append("try{var d=f.contentDocument;");
        s.append("if(d&&d.documentElement)scanDoc(d,frame||f,out);}catch(e){}}}");

        s.append("function tick(){");
        s.append("var list=[];scanDoc(document,null,list);seen=list;");
        s.append("cleanup(document,list);");
        // 同源子框架里的旧图标一起清（框架里换了内容也会留残影）
        s.append("try{var ifs=document.querySelectorAll('iframe');");
        s.append("for(var q=0;q<ifs.length;q++){var fd=null;");
        s.append("try{fd=ifs[q].contentDocument;}catch(e){fd=null;}");
        s.append("if(fd&&fd.documentElement)cleanup(fd,list);}}catch(e){}");
        s.append("for(var i=0;i<list.length;i++){var e=list[i];");
        // 判据：有源就出按钮，不等播放（用户要求「一有播放地址就出现」）
        s.append("var v=e.v,has=false;");
        s.append("try{has=!!(v.currentSrc||v.src||v.srcObject||v.videoWidth>0);");
        s.append("if(!has&&v.querySelector&&v.querySelector('source'))has=true;}catch(err){}");
        s.append("if(!has){if(v.__shFsBtn)v.__shFsBtn.style.display='none';continue;}");
        s.append("makeButton(e);place(e);}}");
        s.append("window.__shFullBtnTick=tick;");

        s.append("try{var mo=new MutationObserver(function(){clearTimeout(mo.__t);");
        s.append("mo.__t=setTimeout(tick,320);});");
        s.append("mo.observe(document.documentElement,{childList:true,subtree:true});}catch(e){}");

        s.append("var lastScroll=0;");
        s.append("window.addEventListener('scroll',function(){var now=Date.now();");
        s.append("if(now-lastScroll<120)return;lastScroll=now;");
        s.append("for(var i=0;i<seen.length;i++)place(seen[i]);},true);");

        s.append("var alive=true;");
        s.append("(function loop(){if(!alive)return;tick();");
        s.append("setTimeout(loop,seen.length>0?1200:3200);})();");
        s.append("window.addEventListener('pagehide',function(){alive=false;});");
        s.append("tick();");
        s.append("})();");
        return s.toString();
    }
}
