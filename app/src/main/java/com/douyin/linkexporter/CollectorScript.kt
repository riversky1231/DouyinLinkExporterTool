package com.douyin.linkexporter

/**
 * JavaScript injected into the visible WebView.
 *
 * It does NOT bypass any CAPTCHA, login, or anti-bot gate: the user interacts with
 * the page directly. Once the author's homepage is loaded, this script passively
 * observes the page's own loaded JSON responses (fetch / XMLHttpRequest) and DOM
 * anchor links, classifies each work as video or image (图文), and reports them
 * back to Kotlin via window.DouyinBridge.
 */
object CollectorScript {

    val INJECT_HOOKS_JS: String = """
        (function() {
            if (window.__dyExporterInjected) {
                if (window.__dyExporterScanDom) window.__dyExporterScanDom();
                return;
            }
            window.__dyExporterInjected = true;
            window.__dyExporterSeen = window.__dyExporterSeen || {};
            window.__dyExporterHasMore = true;
            window.__dyExporterAutoScroll = false;
            window.__dyExporterScrollTimer = null;
            window.__dyExporterIdleRounds = 0;
            window.__dyExporterLastCount = 0;

            function reportItems(items) {
                if (!items || items.length === 0) return;
                if (window.DouyinBridge && window.DouyinBridge.onItemsFound) {
                    try {
                        window.DouyinBridge.onItemsFound(JSON.stringify(items));
                    } catch (e) {}
                }
            }

            function reportStatus(msg) {
                if (window.DouyinBridge && window.DouyinBridge.onStatusUpdate) {
                    try {
                        window.DouyinBridge.onStatusUpdate(String(msg));
                    } catch (e) {}
                }
            }

            function reportDone(reason) {
                if (window.DouyinBridge && window.DouyinBridge.onCollectionFinished) {
                    try {
                        window.DouyinBridge.onCollectionFinished(String(reason));
                    } catch (e) {}
                }
            }

            function classifyItem(item) {
                if (!item) return 'video';
                var awemeType = Number(item.aweme_type);
                // 68 = image album (图文), 150 = image note variant
                if (awemeType === 68 || awemeType === 150) return 'image';
                if (Array.isArray(item.images) && item.images.length > 0) return 'image';
                if (item.image_post_info && Array.isArray(item.image_post_info.images) && item.image_post_info.images.length > 0) {
                    return 'image';
                }
                return 'video';
            }

            function extractShareUrl(item, id, type) {
                var raw = (item && item.share_info && item.share_info.share_url)
                    || (item && item.share_url)
                    || '';
                if (raw && typeof raw === 'string' && raw.indexOf('http') === 0) {
                    var m = raw.match(/\/(video|note)\/(\d+)/);
                    if (m) {
                        var pathType = (type === 'image') ? 'note' : 'video';
                        return 'https://www.douyin.com/' + pathType + '/' + m[2];
                    }
                    return raw.split('?')[0];
                }
                return type === 'image'
                    ? 'https://www.douyin.com/note/' + id
                    : 'https://www.douyin.com/video/' + id;
            }

            function handleAwemeList(list) {
                if (!Array.isArray(list) || list.length === 0) return;
                var found = [];
                for (var i = 0; i < list.length; i++) {
                    var item = list[i];
                    if (!item) continue;
                    var id = String(item.aweme_id || item.awemeId || '').trim();
                    if (!/^\d{5,}$/.test(id)) continue;
                    var type = classifyItem(item);
                    var key = id;
                    // Allow upgrading from 'video' (fallback) to 'image' if API tells us it's an image post
                    if (window.__dyExporterSeen[key] === type) continue;
                    if (window.__dyExporterSeen[key] === 'image' && type === 'video') continue;
                    window.__dyExporterSeen[key] = type;
                    found.push({
                        id: id,
                        type: type,
                        url: extractShareUrl(item, id, type)
                    });
                }
                if (found.length > 0) {
                    reportItems(found);
                }
            }

            function tryParseApiJson(url, text) {
                if (!text || typeof text !== 'string') return;
                if (url && url.indexOf('aweme/post') === -1 && url.indexOf('aweme/v1/web') === -1 && url.indexOf('aweme_list') === -1) {
                    // Quick check in case endpoint name varies
                    if (text.indexOf('"aweme_list"') === -1) return;
                }
                try {
                    var data = JSON.parse(text);
                    if (data && Array.isArray(data.aweme_list)) {
                        handleAwemeList(data.aweme_list);
                        if (typeof data.has_more === 'number') {
                            window.__dyExporterHasMore = data.has_more !== 0;
                        } else if (typeof data.has_more === 'boolean') {
                            window.__dyExporterHasMore = data.has_more;
                        }
                    } else if (data && data.data && Array.isArray(data.data.aweme_list)) {
                        handleAwemeList(data.data.aweme_list);
                        if (typeof data.data.has_more !== 'undefined') {
                            window.__dyExporterHasMore = Boolean(data.data.has_more);
                        }
                    }
                } catch (e) {}
            }

            // Passively observe fetch responses
            if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function() {
                    var reqUrl = '';
                    try {
                        reqUrl = typeof arguments[0] === 'string' ? arguments[0] : (arguments[0] && arguments[0].url) || '';
                    } catch (e) {}
                    return origFetch.apply(this, arguments).then(function(response) {
                        try {
                            if (reqUrl.indexOf('aweme') !== -1) {
                                response.clone().text().then(function(txt) {
                                    tryParseApiJson(reqUrl, txt);
                                }).catch(function() {});
                            }
                        } catch (e) {}
                        return response;
                    });
                };
            }

            // Passively observe XMLHttpRequest responses
            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(method, url) {
                this.__dyReqUrl = typeof url === 'string' ? url : '';
                return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function() {
                this.addEventListener('load', function() {
                    try {
                        if (this.__dyReqUrl && this.__dyReqUrl.indexOf('aweme') !== -1 && (this.responseType === '' || this.responseType === 'text')) {
                            tryParseApiJson(this.__dyReqUrl, this.responseText);
                        }
                    } catch (e) {}
                });
                return origSend.apply(this, arguments);
            };

            // Fallback: scan DOM links for /video/{id} and /note/{id}
            window.__dyExporterScanDom = function() {
                var anchors = document.querySelectorAll('a[href*="/video/"], a[href*="/note/"]');
                var found = [];
                for (var i = 0; i < anchors.length; i++) {
                    var a = anchors[i];
                    var href = a.getAttribute('href') || '';
                    var m = href.match(/\/(video|note)\/(\d{5,})/);
                    if (!m) continue;
                    var pathType = m[1];
                    var id = m[2];
                    var type = pathType === 'note' ? 'image' : 'video';
                    // Check if card shows a "图文" badge when URL is /video/
                    if (type === 'video') {
                        var text = (a.innerText || '');
                        if (text.indexOf('图文') !== -1) {
                            type = 'image';
                        }
                    }
                    if (window.__dyExporterSeen[id]) {
                        if (window.__dyExporterSeen[id] === 'video' && type === 'image') {
                            window.__dyExporterSeen[id] = 'image';
                            found.push({
                                id: id,
                                type: 'image',
                                url: 'https://www.douyin.com/note/' + id
                            });
                        }
                        continue;
                    }
                    window.__dyExporterSeen[id] = type;
                    found.push({
                        id: id,
                        type: type,
                        url: type === 'image'
                            ? 'https://www.douyin.com/note/' + id
                            : 'https://www.douyin.com/video/' + id
                    });
                }
                if (found.length > 0) {
                    reportItems(found);
                }

                // Also try parsing SSR RENDER_DATA if present
                try {
                    var renderEl = document.getElementById('RENDER_DATA');
                    if (renderEl && renderEl.textContent) {
                        var decoded = decodeURIComponent(renderEl.textContent);
                        if (decoded.indexOf('aweme_list') !== -1 || decoded.indexOf('awemeId') !== -1) {
                            var obj = JSON.parse(decoded);
                            scanObjectForAwemes(obj, 0);
                        }
                    }
                } catch (e) {}
            };

            function scanObjectForAwemes(obj, depth) {
                if (!obj || typeof obj !== 'object' || depth > 8) return;
                if (Array.isArray(obj)) {
                    if (obj.length > 0 && obj[0] && (obj[0].aweme_id || obj[0].awemeId)) {
                        handleAwemeList(obj);
                    } else {
                        for (var i = 0; i < obj.length; i++) {
                            scanObjectForAwemes(obj[i], depth + 1);
                        }
                    }
                    return;
                }
                var keys = Object.keys(obj);
                for (var k = 0; k < keys.length; k++) {
                    scanObjectForAwemes(obj[keys[k]], depth + 1);
                }
            }

            window.__dyExporterStartScroll = function() {
                window.__dyExporterAutoScroll = true;
                window.__dyExporterIdleRounds = 0;
                window.__dyExporterLastCount = Object.keys(window.__dyExporterSeen).length;
                if (window.__dyExporterScrollTimer) {
                    clearInterval(window.__dyExporterScrollTimer);
                }
                window.__dyExporterScanDom();
                reportStatus('正在自动滚动抓取...');
                window.__dyExporterScrollTimer = setInterval(function() {
                    if (!window.__dyExporterAutoScroll) {
                        clearInterval(window.__dyExporterScrollTimer);
                        return;
                    }
                    window.__dyExporterScanDom();

                    var currentCount = Object.keys(window.__dyExporterSeen).length;
                    var scrollHeight = Math.max(
                        document.body ? document.body.scrollHeight : 0,
                        document.documentElement ? document.documentElement.scrollHeight : 0
                    );
                    window.scrollTo(0, scrollHeight);

                    // Also try scrolling any scrollable container used by Douyin web
                    var containers = document.querySelectorAll('[data-e2e="user-post-list"], #douyin-right-container, main');
                    for (var i = 0; i < containers.length; i++) {
                        try {
                            containers[i].scrollTop = containers[i].scrollHeight;
                        } catch (e) {}
                    }

                    if (!window.__dyExporterHasMore && currentCount > 0) {
                        window.__dyExporterIdleRounds++;
                        if (window.__dyExporterIdleRounds >= 3) {
                            window.__dyExporterStopScroll();
                            reportDone('已加载全部作品（共 ' + currentCount + ' 条）');
                            return;
                        }
                    }

                    if (currentCount === window.__dyExporterLastCount) {
                        window.__dyExporterIdleRounds++;
                        if (window.__dyExporterIdleRounds >= 8) {
                            window.__dyExporterStopScroll();
                            reportDone('连续未发现新作品，已自动停止（共 ' + currentCount + ' 条）');
                        }
                    } else {
                        window.__dyExporterIdleRounds = 0;
                        window.__dyExporterLastCount = currentCount;
                    }
                }, 1400);
            };

            window.__dyExporterStopScroll = function() {
                window.__dyExporterAutoScroll = false;
                if (window.__dyExporterScrollTimer) {
                    clearInterval(window.__dyExporterScrollTimer);
                    window.__dyExporterScrollTimer = null;
                }
                window.__dyExporterScanDom();
                reportStatus('已停止抓取');
            };

            window.__dyExporterReset = function() {
                window.__dyExporterSeen = {};
                window.__dyExporterHasMore = true;
                window.__dyExporterIdleRounds = 0;
                window.__dyExporterLastCount = 0;
            };

            // Initial passive DOM scan
            setTimeout(function() {
                window.__dyExporterScanDom();
            }, 800);
        })();
    """.trimIndent()

    const val START_SCROLL_JS = "if (window.__dyExporterStartScroll) { window.__dyExporterStartScroll(); }"
    const val STOP_SCROLL_JS = "if (window.__dyExporterStopScroll) { window.__dyExporterStopScroll(); }"
    const val SCAN_DOM_JS = "if (window.__dyExporterScanDom) { window.__dyExporterScanDom(); }"
    const val RESET_JS = "if (window.__dyExporterReset) { window.__dyExporterReset(); }"
}
