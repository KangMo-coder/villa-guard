const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const assert = require('node:assert/strict');

async function check(file) {
  const html = fs.readFileSync(file, 'utf8');
  const script = html.match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^[ \t]*switchRole\("U"\);[ \t]*\r?$/m, '');
  const records = { disabled: {}, texts: {}, elements: [], messages: [] };
  const controls = { append() {} };
  const context = vm.createContext({
    setTimeout, clearTimeout, assert, records,
    window: { addEventListener() {} }, location: { hash: '', pathname: '' },
    document: {
      createElement(tag) {
        const element = { tag, children: [], attributes: {}, setAttribute(k,v) { this.attributes[k] = v; }, appendChild(x) { this.children.push(x); } };
        records.elements.push(element);
        return element;
      },
      getElementById(id) { assert.equal(id, 'controls'); return controls; }
    }
  });
  vm.runInContext(script, context);
  await vm.runInContext(`(async () => {
    // Keep state mutations and renderState real; substitute DOM output boundaries.
    show = function(id) { current = id; };
    message = function(text) { records.messages.push(text); };
    setText = function(key, text) { records.texts[key] = text; };
    disable = function(action, yes, label) { records.disabled[action] = { yes, label }; };
    state = createState();
    const uuid = state.events['EVT-0001'].event_id;
    assert.match(uuid, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    assert.equal(new Set(Object.values(state.events).map(x => x.event_id)).size, 4);
    for (const zone of Object.values(state.zoneSettings)) {
      if (zone.type === 'PRIVATE') {
        assert.ok(zone.door_lock_point);
        assert.ok(zone.door_lock_point.x >= 0 && zone.door_lock_point.x <= 1);
        assert.ok(zone.door_lock_point.y >= 0 && zone.door_lock_point.y <= 1);
      }
    }
    assert.equal(state.zoneSettings['ZONE-01'].door_lock_point, null);
    selectZone('ZONE-02');
    assert.equal(saveRegionMapping(state), null);
    state.doorlockDraft = null;
    assert.match(saveRegionMapping(state), /도어락 위치/);
    const route = '/events/' + uuid;
    assert.equal(eventPath(uuid.toUpperCase()), route);
    assert.throws(() => eventPath('EVT-0001'));
    assert.equal(eventIdFromLocation({ pathname: route, hash: '' }), uuid);
    assert.equal(eventIdFromLocation({ pathname: route + '/', hash: '' }), uuid);
    assert.equal(eventIdFromLocation({ pathname: '/events/' + uuid.toUpperCase(), hash: '' }), uuid);
    assert.equal(eventIdFromLocation({ pathname: '/index.html', hash: '#event=' + uuid }), uuid);
    assert.equal(eventIdFromLocation({ pathname: '/index.html', hash: '#event=EVT-0001' }), 'EVT-0001');
    assert.equal(eventIdFromLocation({ pathname: '/events/EVT-0001', hash: '' }), null);
    assert.equal(eventIdFromLocation({ pathname: '/events/%ZZ', hash: '' }), null);
    assert.equal(eventIdFromLocation({ pathname: route + '/extra', hash: '#event=' + uuid }), null);
    assert.equal(resolveEventKey(uuid), 'EVT-0001');
    assert.equal(resolveEventKey('toString'), null);
    location.pathname = route;
    openEventLocation();
    assert.equal(current, 'U01');
    assert.equal(state.returnEvent, uuid);
    assert.equal(state.authenticated, false);
    location.pathname = '/events/not-a-uuid';
    openEventLocation();
    assert.equal(current, 'U08');
    assert.equal(state.returnEvent, null);
    location.pathname = route;
    openEventLocation();
    completeLogin();
    assert.equal(current, 'U04');
    assert.equal(state.selected, 'EVT-0001');
    assert.equal(state.returnEvent, null);
    openNotification('8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1aff');
    assert.equal(current, 'U08');
    openNotification(state.events['EVT-0004'].event_id);
    assert.equal(current, 'U08');
    openNotification(uuid);
    state.regionMappings['ZONE-02'] = [];
    completeLogin();
    assert.notEqual(current, 'U04');
    location.pathname = '/index.html';
    location.hash = '';
    state = createState();
    const event = state.events[state.selected];
    assert.equal(saveDecision(state, 'FALSE_POSITIVE', 'test'), '접수된 신고가 없습니다.');
    handleResidentAction('suspicious');
    handleResidentAction('unsure');
    handleResidentAction('suspicious');
    assert.equal(event.response_history.length, 3);
    assert.equal(event.response, 'SUSPICIOUS');
    assert.equal(state.operatorNotificationDemo.length, 1);
    assert.equal(state.operatorNotificationDemo[0].event_id, event.event_id);
    handleResidentAction('normal');
    handleResidentAction('cancelReport');
    assert.equal(event.response, 'SUSPICIOUS');
    assert.equal(event.report, false);
    handleResidentAction('normal');
    assert.equal(state.reportDraft.event_id, event.event_id);
    assert.equal(reasonDraft, null);
    assert.equal(state.reportDraft.reason, null);
    const beforeUnselected = JSON.stringify(event);
    handleResidentAction('submitReport');
    assert.equal(state.reportPendingId, null);
    assert.equal(JSON.stringify(event), beforeUnselected);
    assert.match(records.messages.at(-1), /신고 사유를 선택/);
    handle('reason/기타');
    state.reportDraft.memo = '입력 내용 보존';
    state.failNextReport = true;
    handleResidentAction('submitReport');
    assert.equal(state.reportPendingId, state.selected);
    await new Promise(resolve => setTimeout(resolve, 350));
    assert.equal(event.response, 'SUSPICIOUS');
    assert.equal(event.report, false);
    assert.equal(state.reportDraft.memo, '입력 내용 보존');
    assert.ok(state.reportError);
    handleResidentAction('submitReport');
    await new Promise(resolve => setTimeout(resolve, 350));
    assert.equal(current, 'U06');
    assert.equal(event.response, 'NORMAL');
    assert.equal(event.report, true);
    assert.equal(event.response_history.length, 4);
    const residentBefore = JSON.stringify(event);
    assert.ok(saveUserResponse(state, state.selected, 'UNSURE'));
    assert.ok(commitResidentReport(state, state.selected, { reason: 'duplicate' }));
    assert.equal(JSON.stringify(event), residentBefore);
    current = 'A08';
    renderState();
    assert.equal(records.disabled.saveDecision.yes, false);
    assert.equal(records.elements.findLast(x => x.tag === 'textarea').disabled, false);
    assert.ok(saveDecision(state, 'FALSE_POSITIVE', '  '));
    assert.equal(event.decision, null);
    assert.equal(saveDecision(state, 'FALSE_POSITIVE', '정상 출입 확인'), null);
    const verdictBefore = JSON.stringify(event);
    renderState();
    for (const action of ['saveDecision', 'focusReviewMemo', 'decision/FALSE_POSITIVE', 'decision/TRUE_POSITIVE', 'decision/INCONCLUSIVE']) {
      assert.equal(records.disabled[action].yes, true, action);
    }
    assert.equal(records.elements.findLast(x => x.tag === 'textarea').disabled, true);
    assert.match(records.texts.reviewResultPreview, /판정과 근거는 변경할 수 없습니다/);
    assert.match(saveDecision(state, 'TRUE_POSITIVE', '덮어쓰기'), /이미 판정이 저장/);
    handle('decision/TRUE_POSITIVE');
    assert.equal(decisionDraft, 'FALSE_POSITIVE');
    assert.equal(JSON.stringify(event), verdictBefore);
    assert.match(residentStatus(event), /정상 상황으로 확인됐어요/);
    assert.ok(saveUserResponse(state, state.selected, 'SUSPICIOUS'));
    assert.equal(JSON.stringify(event), verdictBefore);
    assert.equal(commitResidentReport(state, 'EVT-0002', { reason: 'pending' }), null);
    state.selected = 'EVT-0002';
    renderState();
    assert.equal(records.disabled.saveDecision.yes, false);
    assert.equal(records.disabled['decision/TRUE_POSITIVE'].yes, false);
    assert.equal(records.elements.findLast(x => x.tag === 'textarea').disabled, false);
    assert.equal(decisionDraft, null);
    state.selected = 'EVT-0001';
    renderState();
    assert.equal(records.disabled.saveDecision.yes, true);
    assert.equal(records.elements.findLast(x => x.tag === 'textarea').value, '정상 출입 확인');
    const camera = data.find(x => x.id === 'A05');
    assert.match(camera.items.find(x => x.text.includes('카메라 설정 · Could')).text, /워커 로컬 설정/);
    assert.match(previews.A05, /워커 로컬 설정/);
    assert.match(previews.A05, /녹화 영상/);
    assert.doesNotMatch(previews.A05, /워커용 RTSP 접속 정보|입력값은 백엔드에 보관/);
    assert.match(previews.A05, /미연결/);
    assert.match(previews.A05, /수신 이력 없음/);
    assert.doesNotMatch(previews.A02, /기준 N은 미확정/);
    assert.doesNotMatch(previews.A03, /운영 상태|운영 중|준비 중/);
    assert.doesNotMatch(previews.A04, /resident101-b|resident201-b/);
    assert.match(previews.A07, /세대:|행동:/);
    assert.match(previews.A08, /입력한 근거는 주민 화면에도 표시돼요/);
    assert.ok(records.elements.filter(x => x.tag === 'label').every(x => x.textContent.includes('주민 화면에도 표시')));
    selectZone('ZONE-01');
    assert.ok(snapshotCaption(state).includes('CAM-01 · 촬영 10/07 10:42'));
    selectZone('ZONE-02');
    assert.ok(snapshotCaption(state).includes('CAM-02 · 촬영 10/07 10:42'));
    selectZone('ZONE-03');
    assert.match(snapshotCaption(state), /CAM-03 · 촬영 - · 수신 이력 없음/);
    current = 'A02';
    renderState();
    assert.match(records.texts['dashboardEvent/EVT-0002'], /주의/);
    current = 'A07';
    renderState();
    assert.ok(records.texts['adminCard/EVT-0002'].includes('10/06 21:10'));
    assert.match(records.texts['adminCard/EVT-0002'], /주의/);
    assert.equal(info['EVT-0002'].action, 'LOITERING');
  })()`, context);
  console.log('PASS', file, ': UUID routes/login return, PRIVATE coordinates, response history, report failure/retry/lock, verdict lock, additional feedback-2 screens/data');
}

check(path.join(__dirname, 'index.html')).catch(error => { console.error(error); process.exitCode = 1; });
