package com.douyin.linkexporter

/**
 * JavaScript injected into the visible WebView.
 *
 * Strictly collects ONLY the current author's own posted works:
 * 1. Extracts target sec_uid from the current /user/{sec_uid} URL.
 * 2. Passively observes ONLY /aweme/post responses matching the target sec_uid
 *    (explicitly ignoring favorite/related/feed/recommend/collect/search endpoints)
 *    and verifies item.author.sec_uid when present.
 * 3. DOM fallback scans ONLY inside [data-e2e="user-post-list"] (never the whole page).
 */
object CollectorScript {

    val INJECT_HOOKS_JS: String = """
        (function() {
            if (window.__dyExporterInjected) {
                return;
            }
            window.__dyExporterInjected = true;
            window.__dyExporterSeen = window.__dyExporterSeen || {};
            window.__dyExporterHasMore = true;
            window.__dyExporterAutoScroll = false;
            window.__dyExporterScrollTimer = null;
            window.__dyExporterIdleRounds = 0;
            window.__dyExporterLastCount = 0;
            window.__dyExporterTargetSecUid = '';
            window.__dyExporterApiCaptured = false;
            window.__dyExporterAuthorName = '';
            window.__dyExporterDouyinId = '';

            function getCurrentSecUid() {
                try {
                    var m = location.pathname.match(/\/user\/([A-Za-z0-9_-]+)/);
                    return m ? m[1] : '';
                } catch (e) {
                    return '';
                }
            }

            function ensureTargetAuthor() {
                var cur = getCurrentSecUid();
                if (cur && cur !== window.__dyExporterTargetSecUid) {
                    window.__dyExporterTargetSecUid = cur;
                    window.__dyExporterSeen = {};
                    window.__dyExporterHasMore = true;
                    window.__dyExporterIdleRounds = 0;
                    window.__dyExporterLastCount = 0;
                    window.__dyExporterApiCaptured = false;
                    window.__dyExporterAuthorName = '';
                    window.__dyExporterDouyinId = '';
                    if (window.DouyinBridge && window.DouyinBridge.onAuthorChanged) {
                        try {
                            window.DouyinBridge.onAuthorChanged(cur);
                        } catch (e) {}
                    }
                }
                scanAuthorProfileFromDom(cur);
                return cur;
            }

            function reportAuthorProfile(secUid, nickname, douyinId) {
                var cleanName = (nickname || '').trim();
                var cleanId = (douyinId || '').trim();
                var updated = false;
                if (cleanName && cleanName !== window.__dyExporterAuthorName) {
                    window.__dyExporterAuthorName = cleanName;
                    updated = true;
                }
                if (cleanId && cleanId !== window.__dyExporterDouyinId) {
                    window.__dyExporterDouyinId = cleanId;
                    updated = true;
                }
                if (updated && window.DouyinBridge && window.DouyinBridge.onAuthorProfile) {
                    try {
                        window.DouyinBridge.onAuthorProfile(
                            secUid || window.__dyExporterTargetSecUid || '',
                            window.__dyExporterAuthorName || '',
                            window.__dyExporterDouyinId || ''
                        );
                    } catch (e) {}
                }
            }

            function scanAuthorProfileFromDom(secUid) {
                try {
                    var name = '';
                    var h1 = document.querySelector('[data-e2e="user-info"] h1') || document.querySelector('h1');
                    if (h1 && h1.innerText) {
                        name = h1.innerText.trim().split('\n')[0].trim();
                    }
                    if (!name && document.title) {
                        var t = document.title
                            .replace(/的抖音主页\s*[-–—]\s*抖音.*$/, '')
                            .replace(/的抖音\s*[-–—]\s*抖音.*$/, '')
                            .replace(/\s*[-–—]\s*抖音.*$/, '')
                            .trim();
                        if (t && t !== '抖音' && t !== '抖音-记录美好生活') {
                            name = t;
                        }
                    }

                    var douyinId = '';
                    var infoEl = document.querySelector('[data-e2e="user-info"]') || document.body;
                    if (infoEl && infoEl.innerText) {
                        var snippet = infoEl.innerText.slice(0, 1500);
                        var idMatch = snippet.match(/抖音号\s*[：:]\s*([A-Za-z0-9_.-]+)/);
                        if (idMatch && idMatch[1]) {
                            douyinId = idMatch[1].trim();
                        }
                    }

                    if (name || douyinId) {
                        reportAuthorProfile(secUid, name, douyinId);
                    }
                } catch (e) {}
            }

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

            function isAuthorPostEndpoint(url) {
                if (!url || typeof url !== 'string') return false;
                var lower = url.toLowerCase();
                // Must be the author's posted works endpoint
                if (lower.indexOf('/aweme/post') === -1) return false;
                // Strictly reject noise endpoints
                var blocked = [
                    'favorite', 'related', 'feed', 'collect', 'history',
                    'recommend', 'search', 'comment', 'hot', 'mix/', 'listcollection',
                    'following', 'follower', 'notice'
                ];
                for (var i = 0; i < blocked.length; i++) {
                    if (lower.indexOf(blocked[i]) !== -1) return false;
                }
                // If request specifies sec_user_id, ensure it matches current author page
                var target = ensureTargetAuthor();
                if (target) {
                    var m = url.match(/[?&]sec_user_id=([^&]+)/);
                    if (m && decodeURIComponent(m[1]) !== target) {
                        return false;
                    }
                }
                return true;
            }

            function handleAwemeList(list) {
                if (!Array.isArray(list) || list.length === 0) return;
                var target = ensureTargetAuthor();
                var found = [];
                for (var i = 0; i < list.length; i++) {
                    var item = list[i];
                    if (!item) continue;
                    // Double-check author sec_uid when present to eliminate any recommended noise
                    if (target && item.author && item.author.sec_uid && item.author.sec_uid !== target) {
                        continue;
                    }
                    if (item.author) {
                        var apiName = (item.author.nickname || '').trim();
                        var apiDouyinId = (item.author.unique_id || item.author.short_id || '').trim();
                        if (apiName || apiDouyinId) {
                            reportAuthorProfile(target || (item.author.sec_uid || ''), apiName, apiDouyinId);
                        }
                    }
                    var id = String(item.aweme_id || item.awemeId || '').trim();
                    if (!/^\d{5,}$/.test(id)) continue;
                    var type = classifyItem(item);
                    if (window.__dyExporterSeen[id] === type) continue;
                    if (window.__dyExporterSeen[keyOr(id)] === 'image' && type === 'video') continue;
                    window.__dyExporterSeen[id] = type;
                    found.push({
                        id: id,
                        type: type,
                        url: extractShareUrl(item, id, type)
                    });
                }
                if (found.length > 0) {
                    window.__dyExporterApiCaptured = true;
                    reportItems(found);
                }
            }

            function keyOr(id) {
                return id;
            }

            function tryParseApiJson(url, text) {
                if (!isAuthorPostEndpoint(url)) return;
                if (!text || typeof text !== 'string') return;
                try {
                    var data = JSON.parse(text);
                    var list = null;
                    var hasMore = undefined;
                    if (data && Array.isArray(data.aweme_list)) {
                        list = data.aweme_list;
                        hasMore = data.has_more;
                    } else if (data && data.data && Array.isArray(data.data.aweme_list)) {
                        list = data.data.aweme_list;
                        hasMore = data.data.has_more;
                    }
                    if (list) {
                        handleAwemeList(list);
                        if (typeof hasMore === 'number') {
                            window.__dyExporterHasMore = hasMore !== 0;
                        } else if (typeof hasMore === 'boolean') {
                            window.__dyExporterHasMore = hasMore;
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
                        reqUrl = typeof arguments[0] === 'string'
                            ? arguments[0]
                            : (arguments[0] && arguments[0].url) || '';
                    } catch (e) {}
                    return origFetch.apply(this, arguments).then(function(response) {
                        try {
                            if (isAuthorPostEndpoint(reqUrl)) {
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
                        if (isAuthorPostEndpoint(this.__dyReqUrl) &&
                            (this.responseType === '' || this.responseType === 'text')) {
                            tryParseApiJson(this.__dyReqUrl, this.responseText);
                        }
                    } catch (e) {}
                });
                return origSend.apply(this, arguments);
            };

            // Strict DOM fallback: ONLY scan inside the author's own post list container
            window.__dyExporterScanDom = function() {
                ensureTargetAuthor();
                var container = document.querySelector('[data-e2e="user-post-list"]');
                if (!container) {
                    // Do NOT fall back to scanning the whole document (avoids recommended/related noise)
                    return;
                }
                var anchors = container.querySelectorAll('a[href*="/video/"], a[href*="/note/"]');
                var found = [];
                for (var i = 0; i < anchors.length; i++) {
                    var a = anchors[i];
                    var href = a.getAttribute('href') || '';
                    var m = href.match(/\/(video|note)\/(\d{5,})/);
                    if (!m) continue;
                    var pathType = m[1];
                    var id = m[2];
                    var type = pathType === 'note' ? 'image' : 'video';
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
            };

            window.__dyExporterStartScroll = function() {
                ensureTargetAuthor();
                window.__dyExporterAutoScroll = true;
                window.__dyExporterIdleRounds = 0;
                window.__dyExporterLastCount = Object.keys(window.__dyExporterSeen).length;
                if (window.__dyExporterScrollTimer) {
                    clearInterval(window.__dyExporterScrollTimer);
                }
                window.__dyExporterScanDom();
                reportStatus('正在自动滚动抓取当前作者作品...');
                window.__dyExporterScrollTimer = setInterval(function() {
                    if (!window.__dyExporterAutoScroll) {
                        clearInterval(window.__dyExporterScrollTimer);
                        return;
                    }
                    ensureTargetAuthor();
                    window.__dyExporterScanDom();

                    var currentCount = Object.keys(window.__dyExporterSeen).length;
                    var scrollHeight = Math.max(
                        document.body ? document.body.scrollHeight : 0,
                        document.documentElement ? document.documentElement.scrollHeight : 0
                    );
                    window.scrollTo(0, scrollHeight);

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
                            reportDone('已抓取当前作者全部作品（共 ' + currentCount + ' 条）');
                            return;
                        }
                    }

                    if (currentCount === window.__dyExporterLastCount) {
                        window.__dyExporterIdleRounds++;
                        if (window.__dyExporterIdleRounds >= 7) {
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
                window.__dyExporterApiCaptured = false;
            };

            window.__dyExporterScanProfile = function() {
                ensureTargetAuthor();
            };

            ensureTargetAuthor();
        })();
    """.trimIndent()

    const val START_SCROLL_JS = "if (window.__dyExporterStartScroll) { window.__dyExporterStartScroll(); }"
    const val STOP_SCROLL_JS = "if (window.__dyExporterStopScroll) { window.__dyExporterStopScroll(); }"
    const val SCAN_DOM_JS = "if (window.__dyExporterScanDom) { window.__dyExporterScanDom(); }"
    const val SCAN_PROFILE_JS = "if (window.__dyExporterScanProfile) { window.__dyExporterScanProfile(); }"
    const val RESET_JS = "if (window.__dyExporterReset) { window.__dyExporterReset(); }"
}
