/*
 * 앱 설치(PWA)용 서비스워커 — 2026-12-09
 *  설치 가능한 앱으로 인식되게 하는 용도만 있다. 아무것도 저장(캐시)하지 않는다.
 *  → 모든 요청은 지금처럼 그대로 서버로 간다 (예전 화면 · 다른 사업장 데이터가 남을 일 없음).
 */
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (e) { e.waitUntil(self.clients.claim()); });

/* 바탕화면 알림을 누르면 열려 있는 앱 창으로 (없으면 새로 연다) */
self.addEventListener('notificationclick', function (e) {
    e.notification.close();
    e.waitUntil(self.clients.matchAll({type: 'window', includeUncontrolled: true}).then(function (list) {
        for (var i = 0; i < list.length; i++) if ('focus' in list[i]) return list[i].focus();
        return self.clients.openWindow('/sports/');
    }));
});
