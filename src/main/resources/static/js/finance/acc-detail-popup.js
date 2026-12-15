/*
 * 재무상태표 계정별 상세내역 팝업 (원본 w_book20_pop2 / d_book01 · d_book01_01 · d_book20_pop_prt) — 2026-12-09
 *  통합재무상태표 · 사업구분별재무상태표에서 줄을 두 번 누르면 연다.
 *  AccDetailPopup.open({indate, frdate, todate, acccd, accnm, spjangnm})
 *   - 기초(전기이월) 한 줄 → 기간 전표 → 월마다 「월계」 · 「누계」, 맨 아래 「합계」
 *   - [항별 정렬] / [일자별 정렬] (원본 b_1 버튼), 엑셀, 인쇄
 */
(function (global) {
 'use strict';
 const API = '/api/finance/acc_detail/read';
 const esc = v => String(v == null ? '' : v).replace(/[&<>"]/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c]));
 const n0 = v => (v == null || v === '' || Number(v) === 0) ? '' : Number(v).toLocaleString('ko-KR');
 const num = v => Number(v) || 0;
 const n00 = v => (v == null || v === '') ? '' : Number(v).toLocaleString('ko-KR');   // 화면 : 0 도 표시
 const msName = v => { const m = (mssecList || []).find(x => String(x.value) === String(v)); return m ? m.text : (v == null ? '' : v); };
 const dt = d => { d = String(d || ''); return d.length === 8 ? d.slice(0, 4) + '-' + d.slice(4, 6) + '-' + d.slice(6) : d; };
 const iso = d => { d = String(d || '').replace(/[^0-9]/g, ''); return d.length === 8 ? dt(d) : ''; };
 const SEC = {'1': '세입', '2': '세출', '3': '대체'};

 let popup = null, mssecList = null;

 function css() {
  if (document.getElementById('acd-style')) return;
  const s = document.createElement('style');
  s.id = 'acd-style';
  s.textContent = `
   .acd { display: flex; flex-direction: column; height: 100%; padding: 4px; box-sizing: border-box; gap: 8px; }
   .acd-sh { width: 100%; border-collapse: collapse; font-size: 13px; margin-bottom: 8px; }
   .acd-sh th, .acd-sh td { border: 1px solid #d5d9e0; padding: 5px 8px; text-align: left; }
   .acd-sh th { background: #f3f5f8; width: 80px; font-weight: 700; color: #4d4d4d; }
   .acd-sg { height: 300px; margin-bottom: 8px; }
   .acd-sl th { width: 70px; } .acd-sl td { min-width: 90px; }
   .acd-bar { display: flex; flex-wrap: wrap; gap: 6px 12px; align-items: center; font-size: 13px; }
   .acd-bar label { font-weight: 700; color: #4d4d4d; }
   .acd-bar input[type=date] { width: 140px; }
   .acd-bar select { width: 130px !important; }
   .acd-bar .sp { margin-left: auto; display: flex; gap: 6px; }
   .acd-grid { flex: 1 1 auto; min-height: 0; overflow: auto; }
   .acd-grid tr.acd-bf td { background: #f5f7f9; color: #52626D; }
   .acd-grid tr.acd-m td { background: #fff7e6; font-weight: 700; }
   .acd-grid tr.acd-c td { background: #eef3fb; font-weight: 700; color: #1F4E8C; }
   .acd-grid tr.acd-t td { background: #e1eaf6; font-weight: 700; }
   .acd-grid tr.acd-a td { background: #fff1f1; font-weight: 700; color: #B3361F; }`;
  document.head.appendChild(s);
 }

 /** 손익상세전표 (원본 d_book21_pop01 · 02 · 03) : 계정마다 묶고 「계정 계」, 맨 아래 「누계」 */
 function buildByAcc(raw) {
  const out = [];
  let cur = null, ad = 0, ac = 0, nm = '', td = 0, tc = 0;
  const flush = () => { if (cur !== null) out.push({_k: 'a', accnm: nm, summy: nm + ' 계', dramt: ad, cramt: ac}); };
  raw.forEach(r => {
   if (r.acccd !== cur) { flush(); cur = r.acccd; nm = r.accnm || r.acccd; ad = 0; ac = 0; }
   const d = num(r.dramt), c = num(r.cramt);
   ad += d; ac += c; td += d; tc += c;
   const bf = r.yymmdd === '00000000';
   out.push(Object.assign({}, r, {_k: bf ? 'bf' : '', _date: bf ? '' : dt(r.yymmdd), it2nm: bf ? '전일이월' : r.it2nm, summy: bf ? '' : r.summy,
    _sec: SEC[String(r.section || '').trim()] || r.section || ''}));
  });
  flush();
  out.push({_k: 'c', summy: '누계', dramt: td, cramt: tc});
  return out;
 }

 /** 원본 d_book22_pop04 : DW 는 월 묶음(left(yymmdd,6)) 「계」로 되어 있지만 실제 PB 화면은
  *  월마다 끊기지 않고 맨 끝에 「계」 한 줄(전일이월 포함 전체 합)만 나온다 → 화면대로 맞춤 */
 function buildItem(raw) {
  const out = [];
  let td = 0, tc = 0;
  const flush = () => out.push({_k: 'm', summy: '계', dramt: td, cramt: tc});
  raw.forEach(r => {
   td += num(r.dramt); tc += num(r.cramt);
   const bf = r.yymmdd === '00000000';
   out.push(Object.assign({}, r, {_k: bf ? 'bf' : '', _date: bf ? '' : dt(r.yymmdd), it2nm: bf ? '전일이월' : r.it2nm,
    _sec: SEC[String(r.section || '').trim()] || r.section || ''}));
  });
  flush();
  // PB 처럼 바로 위 전표와 같은 일자 · 항은 비운다
  let pd = null, pi = null;
  out.forEach(r => {
   if (r._k) { pd = pi = null; return; }
   const d = r._date, i = r.it1nm;
   if (d === pd) r._date = ''; else pi = null;
   if (i && i === pi) r.it1nm = '';
   pd = d; pi = i;
  });
  return out;
 }

 /** 원본 행 → 화면 행 (기초 한 줄 + 월계 · 누계) */
 function build(raw, byDate) {
  const bf = raw.filter(r => r.yymmdd === '00000000');
  const rows = raw.filter(r => r.yymmdd !== '00000000');
  const out = [];
  let bd = 0, bc = 0;
  bf.forEach(r => { bd += num(r.dramt); bc += num(r.cramt); });
  if (bf.length) {
  out.push({_k: 'bf', acccd: bf[0].acccd, accnm: bf[0].accnm, it2nm: '전일이월', summy: '', dramt: bd, cramt: bc});
  out.push({_k: 'm', summy: '00월 소계', dramt: bd, cramt: bc});
 }
  if (!byDate) rows.sort((a, b) => String(a.it1cd || '').localeCompare(b.it1cd || '') || String(a.it2cd || '').localeCompare(b.it2cd || '')
   || String(a.yymmdd).localeCompare(b.yymmdd) || String(a.spnum).localeCompare(b.spnum));
  let cd = bd, cc = bc, md = 0, mc = 0, ym = null, td = 0, tc = 0;
  const flush = () => {
   if (ym == null) return;
   out.push({_k: 'm', summy: ym.slice(4, 6) + '월 소계', dramt: md, cramt: mc});
  };
  rows.forEach(r => {
   const m = String(r.yymmdd).slice(0, 6);
   if (byDate && ym !== null && m !== ym) { flush(); md = 0; mc = 0; }
   ym = m;
   const d = num(r.dramt), c = num(r.cramt);
   md += d; mc += c; cd += d; cc += c; td += d; tc += c;
   out.push(Object.assign({}, r, {_k: '', _date: dt(r.yymmdd), _sec: SEC[String(r.section || '').trim()] || r.section || ''}));
  });
  if (byDate) flush();
  out.push({_k: 'c', summy: '누계', dramt: cd, cramt: cc});
  // PB 처럼 바로 위 전표와 같은 일자 · 항은 비운다
  let pd = null, pi = null;
  out.forEach(r => {
   if (r._k) { pd = pi = null; return; }
   const d = r._date, i = r.it1nm;
   if (d === pd) r._date = ''; else pi = null;
   if (i && i === pi) r.it1nm = '';
   pd = d; pi = i;
  });
  return out;
 }


 /** 원본 w_tb_a009_popup : 전표 보기 (조회 전용) — 상세내역 줄 더블클릭 */
 let slipPop = null;
 function openSlip(spdate, spnum) {
  const E = '/api/account_management/slip_entry';
  const d8 = String(spdate || '').replace(/[^0-9]/g, '');
  if (d8.length !== 8 || !spnum) return;
  const BP = {'1': '고유목적', '2': '수익', '3': '공통'}, DC = {'1': '차변', '2': '대변'};
  const $c = $(`<div class="content_wrap popup acd">
    <table class="acd-sh"><tbody>
     <tr><th>전표일자</th><td class="h-dt"></td><th>전표번호</th><td class="h-no"></td><th>입출구분</th><td class="h-io"></td><th>사업구분</th><td class="h-bp"></td></tr>
     <tr><th>제목</th><td colspan="7" class="h-sub"></td></tr>
     <tr><th>비고</th><td colspan="7" class="h-rm" style="white-space:pre-wrap"></td></tr>
    </tbody></table>
    <div class="acd-sg"></div>
    <table class="acd-sh acd-sl"><tbody>
     <tr><th>거래처</th><td class="l-clt"></td><th>계좌번호</th><td class="l-bank"></td><td class="l-bnm"></td></tr>
     <tr><th>카드</th><td class="l-card"></td><th>재원</th><td class="l-ms"></td><td class="l-acc"></td></tr>
    </tbody></table>
    <div class="acd-bar" style="justify-content:flex-end"><span class="sp"><button type="button" class="btn btn-delete acd-sc">닫기</button></span></div>
   </div>`);
  if (slipPop) { slipPop.close(); slipPop = null; }
  slipPop = new PopupDraggable('전표 보기 — ' + dt(d8) + ' / ' + spnum);
  slipPop.open({width: 1100, height: 700, $content: $c});
  $c.find('.acd-sc').on('click', () => { if (slipPop) { slipPop.close(); slipPop = null; } });
  const g = new EditTable($c.find('.acd-sg')[0], {
   saveKey: 'fs_slip_view', readOnly: true, emptyText: '자료가 없습니다.',
   // 원본 전표popup 아래칸 : 고른 분개 줄의 거래처 · 카드 · 계좌 · 재원
   onSelect: l => {
    l = l || {};
    const j = (...v) => v.map(x => String(x == null ? '' : x).trim()).filter(Boolean).join('  ');
    $c.find('.l-clt').text(l._k ? '' : j(l.cltcd, l.cltnm));
    $c.find('.l-card').text(l._k ? '' : j(l.cardnum || l.cardcd, l.cardnm));
    $c.find('.l-bank').text(l._k ? '' : j(l.bankcd));
    $c.find('.l-bnm').text(l._k ? '' : j(l.banknm));
    $c.find('.l-acc').text(l._k ? '' : j(l.accnum));
    $c.find('.l-ms').text(l._k ? '' : (l._ms || ''));
   },
   rowClass: r => r._k ? 'acd-' + r._k : '',
   columns: [
    {key: 'acccd', header: '코드', width: 55, align: 'center'},
    {key: 'accnm', header: '관명(계정)', width: '1*'},
    {key: '_dc', header: '차대', width: 50, align: 'center'},
    {key: 'it1nm', header: '항', width: '1*'},
    {key: 'it2nm', header: '목', width: '1*'},
    {key: 'summy', header: '산출내역', width: '2*'},
    {key: 'dramt', header: '차변금액', width: 110, align: 'right', format: n00},
    {key: 'cramt', header: '대변금액', width: 110, align: 'right', format: n00},
    {key: '_ms', header: '재원', width: 60, align: 'center'}
   ]
  });
  AjaxUtil.getAsyncData(E + '/getHeader', {spdate: d8, spnum: spnum}, res => {
   const h = res && res.data && (Array.isArray(res.data) ? res.data[0] : res.data);
   if (!h) return;
   $c.find('.h-dt').text(dt(d8)); $c.find('.h-no').text(spnum);
   $c.find('.h-io').text(SEC[String(h.tiosec || '').trim()] || h.tiosec || '');
   $c.find('.h-bp').text(BP[String(h.busipur || '').trim()] || h.busipur || '');
   $c.find('.h-sub').text(h.subject || '');
   $c.find('.h-rm').text(h.remark || h.bigo || h.remarks || '');
  });
  AjaxUtil.getAsyncData(E + '/getLines', {spdate: d8, spnum: spnum}, res => {
   const L = ((res && res.data) || []).map(l => Object.assign({}, l, {_dc: DC[String(l.drcr || '').trim()] || '', _ms: l.mssecnm || msName(l.mssec || l.msseccd)}));
   // 차변 → 대변 순 (같은 쪽은 전표 순번대로)
   const dcn = l => String(l.drcr || '').trim() === '2' ? 2 : 1, sq = l => Number(l.spseq) || 0;
   L.sort((a, b) => dcn(a) - dcn(b) || sq(a) - sq(b));
   let td = 0, tc = 0; L.forEach(l => { td += num(l.dramt); tc += num(l.cramt); });
   if (L.length) L.push({_k: 'c', summy: '합계', dramt: td, cramt: tc});
   g.setData(L);
  });
 }

 function open(o) {
  css();
  if (popup) { popup.close(); popup = null; }
  const $c = $(`<div class="content_wrap popup acd">
    <div class="acd-bar">
     <label>기준일자</label><input type="date" class="acd-fr"> ~ <input type="date" class="acd-to">
     <label>재원구분</label><select class="acd-ms"><option value="">전체</option></select>
     <label>세입/세출</label><select class="acd-io"><option value="">전체</option><option value="1">세입</option><option value="2">세출</option><option value="3">대체</option></select>
     <label>사업구분</label><select class="acd-bp"><option value="">전체</option><option value="1">고유목적</option><option value="2">수익</option><option value="3">공통</option></select>
     <span class="sp">
      <button type="button" class="btn btn-delete acd-q">조회</button>
      <button type="button" class="btn btn-delete acd-sort">항별 정렬</button>
      <button type="button" class="btn btn-delete acd-x">엑셀</button>
      <button type="button" class="btn btn-delete acd-p">인쇄</button>
      <button type="button" class="btn btn-delete acd-close">닫기</button>
     </span>
    </div>
    <div class="acd-grid"></div>
   </div>`);
  popup = new PopupDraggable(['1', '2', '3'].includes(String(o.acccd)) ? (o.accnm || '손익상세전표') : '계정별 상세내역 — ' + (o.accnm || '').trim() + ' (' + o.acccd + ')');
  popup.open({width: 1200, height: 720, $content: $c});

  $c.find('.acd-fr').val(iso(o.frdate));
  $c.find('.acd-to').val(iso(o.todate));

  const grid = new EditTable($c.find('.acd-grid')[0], {
   saveKey: 'fs_acc_detail', readOnly: true, emptyText: '자료가 없습니다.',
   onDblClick: r => { if (r && !r._k && r.spnum) openSlip(r.yymmdd, r.spnum); },
   rowClass: r => r._k ? 'acd-' + r._k : '',
   columns: [
    {key: 'mssec', header: '재원', width: 60, align: 'center', format: v => msName(v)},
    {key: '_date', header: '전표일자', width: 95, align: 'center'},
    {key: 'acccd', header: '코드', width: 55, align: 'center'},
    {key: 'accnm', header: '관', width: '1*'},
    {key: 'it1nm', header: '항', width: '1*'},
    {key: 'it2nm', header: '목', width: '1*'},
    {key: '_sec', header: '구분', width: 50, align: 'center'},
    {key: 'summy', header: '산출내역', width: '2*'},
    {key: 'dramt', header: '차변금액', width: 120, align: 'right', format: n00},
    {key: 'cramt', header: '대변금액', width: 120, align: 'right', format: n00},
    // 합계잔액시산표 상세(원본 d_book22_pop)만 : 거래처 · 계좌번호 · 계좌명칭
    {key: 'cltnm', header: '거래처', width: 120, visible: !!o.extra},
    {key: 'accnum', header: '계좌번호', width: 130, visible: !!o.extra},
    {key: 'banknm', header: '계좌명칭', width: '1*', visible: !!o.extra}
   ]
  });

  let byDate = true, raw = [];
  const group = o.src === 'pl' && ['1', '2', '3'].includes(String(o.acccd));
  if (group || o.it1cd != null) $c.find('.acd-sort').hide();   // pop04 의 정렬 버튼은 d_book01 로 바꿔 항 조건이 풀리는 원본 버그라 뺌
  const show = () => grid.setData(group ? buildByAcc(raw) : o.it1cd != null ? buildItem(raw) : build(raw, byDate));
  const query = () => {
   const fr = $c.find('.acd-fr').val(), to = $c.find('.acd-to').val();
   if (!fr || !to) { Alert.alert('', '기준일자를 입력하세요.'); return; }
   AjaxUtil.getAsyncData(API, {indate: o.indate, frdate: fr, todate: to, acccd: o.acccd,
    mssec: $c.find('.acd-ms').val(), busipur: $c.find('.acd-bp').val(), tiosec: $c.find('.acd-io').val(), src: o.src || '',
    ...(o.it1cd != null ? {it1cd: o.it1cd} : {})}, res => {
    if (res && res.success === false) { Alert.alert('', res.message); return; }
    raw = (res && res.data) || [];
    show();
   });
  };

  // 재원구분 목록 (한 번만)
  const fillMs = list => list.forEach(m => $c.find('.acd-ms').append($('<option>').val(m.value).text(m.text)));
  if (mssecList) fillMs(mssecList);
  else AjaxUtil.getAsyncData('/api/account_management/slip_entry/mssec', {}, res => { mssecList = (res && res.data) || []; fillMs(mssecList); if (raw.length) show(); });

  $c.find('.acd-q').on('click', query);
  $c.find('.acd-ms, .acd-bp, .acd-io').on('change', query);
  $c.find('.acd-sort').on('click', function () {
   byDate = !byDate;
   $(this).text(byDate ? '항별 정렬' : '일자별 정렬');
   show();
  });
  $c.find('.acd-x').on('click', () => grid.exportXlsx('재무상태표 상세_' + (o.accnm || o.acccd).trim()));
  $c.find('.acd-p').on('click', () => print(grid.getView(), o, $c));
  $c.find('.acd-close').on('click', () => { if (popup) { popup.close(); popup = null; } });
  query();
 }

 /** 원본 d_book20_pop_prt : 「계정별 상세내역」 */
 function print(rows, o, $c) {
  if (!rows.length) { Alert.alert('', '출력할 자료가 없습니다.'); return; }
  const w = window.open('', '_blank', 'width=1100,height=800');
  if (!w) { Alert.alert('', '팝업이 차단되어 인쇄창을 열 수 없습니다. 브라우저 팝업 차단을 해제하세요.'); return; }
  const body = rows.map(r => `<tr class="${r._k || ''}"><td class="c">${esc(msName(r.mssec))}</td><td class="c">${esc(r._date)}</td><td class="c">${esc(r.acccd)}</td>
    <td>${esc(r.accnm)}</td><td>${esc(r.it1nm)}</td><td>${esc(r.it2nm)}</td><td class="c">${esc(r._sec)}</td><td>${esc(r.summy)}</td>
    <td class="r">${n0(r.dramt)}</td><td class="r">${n0(r.cramt)}</td></tr>`).join('');
  w.document.open();
  w.document.write(`<!DOCTYPE html><html><head><meta charset="UTF-8"><title>계정별 상세내역</title><style>
   @page { size: A4 landscape; margin: 10mm; }
   body { font-family: '맑은 고딕','Malgun Gothic',sans-serif; font-size: 9pt; margin: 0; }
   h1 { text-align: center; font-size: 20pt; letter-spacing: 4px; margin: 0 0 2mm; }
   .sub { text-align: center; margin-bottom: 4mm; }
   .info { display: flex; justify-content: space-between; margin-bottom: 2mm; }
   table { width: 100%; border-collapse: collapse; table-layout: fixed; }
   th, td { border: 1px solid #000; padding: 0 1.5mm; height: 6mm; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
   th { background: #eee; } thead { display: table-header-group; } tr { page-break-inside: avoid; }
   .c { text-align: center; } .r { text-align: right; } tr.m td, tr.c td, tr.t td { font-weight: 700; }
  </style></head><body>
   <h1>계정별 상세내역</h1>
   <div class="sub">${esc((o.accnm || '').trim())} (${esc(o.acccd)}) · ${esc($c.find('.acd-fr').val())} ~ ${esc($c.find('.acd-to').val())}</div>
   <div class="info"><span>${esc(o.spjangnm || '')}</span><span>단위 : (원)</span></div>
   <table><colgroup><col style="width:5%"><col style="width:9%"><col style="width:5%"><col style="width:12%"><col style="width:12%"><col style="width:12%"><col style="width:5%"><col style="width:20%"><col style="width:10%"><col style="width:10%"></colgroup>
    <thead><tr><th>재원</th><th>전표일자</th><th>코드</th><th>관</th><th>항</th><th>목</th><th>구분</th><th>산출내역</th><th>차변금액</th><th>대변금액</th></tr></thead>
    <tbody>${body}</tbody></table></body></html>`);
  w.document.close();
  w.focus();
  setTimeout(() => w.print(), 300);
 }


 /** 원본 w_book22_pop03 / d_book22_pop03 : 계정의 항(it1cd)별 차변 · 대변 합계. 기초 · 기간 이전 전표는 항이 빈 한 줄로 */
 let itemPop = null;
 function openItems(o) {
  css();
  const $c = $(`<div class="content_wrap popup acd">
    <div class="acd-bar">
     <label>기준일자</label><input type="date" class="acd-fr"> ~ <input type="date" class="acd-to">
     <label>재원구분</label><select class="acd-ms"><option value="">전체</option></select>
     <label>세입/세출</label><select class="acd-io"><option value="">전체</option><option value="1">세입</option><option value="2">세출</option><option value="3">대체</option></select>
     <label>사업구분</label><select class="acd-bp"><option value="">전체</option><option value="1">고유목적</option><option value="2">수익</option><option value="3">공통</option></select>
     <span class="sp">
      <button type="button" class="btn btn-delete acd-q">조회</button>
      <button type="button" class="btn btn-delete acd-x">엑셀</button>
      <button type="button" class="btn btn-delete acd-close">닫기</button>
     </span>
    </div>
    <div class="acd-grid"></div>
   </div>`);
  if (itemPop) { itemPop.close(); itemPop = null; }
  itemPop = new PopupDraggable('항별 합계 — ' + String(o.accnm || '').trim() + ' (' + o.acccd + ')');
  itemPop.open({width: 1200, height: 680, $content: $c});
  $c.find('.acd-fr').val(iso(o.frdate)); $c.find('.acd-to').val(iso(o.todate));
  const g = new EditTable($c.find('.acd-grid')[0], {
   saveKey: 'fs_acc_items', readOnly: true, emptyText: '자료가 없습니다.', sortable: false,
   footerLabel: '합계', footerLabelKey: 'it1nm',
   columns: [
    {key: 'acccd', header: '코드', width: 70, align: 'center'},
    {key: 'accnm', header: '관', width: '1*'},
    {key: 'it1nm', header: '항', width: '1.6*'},
    {key: 'dramt', header: '차변금액', width: 130, align: 'right', format: n00, sum: true},
    {key: 'cramt', header: '대변금액', width: 130, align: 'right', format: n00, sum: true}
   ],
   // 원본 dw_1 DoubleClicked → w_book22_pop04 (그 항의 상세)
   onDblClick: r => {
    if (!r) return;
    const fr = $c.find('.acd-fr').val().replace(/-/g, ''), to = $c.find('.acd-to').val().replace(/-/g, '');
    open({indate: fr.slice(0, 4) + '0000', frdate: fr, todate: to, acccd: o.acccd,
     accnm: String(o.accnm || '').trim() + ' / ' + (r.it1nm || '(항 없음)'), spjangnm: o.spjangnm, extra: false, it1cd: r.it1cd || ''});
   }
  });
  const query = () => {
   const fr = $c.find('.acd-fr').val(), to = $c.find('.acd-to').val();
   if (!fr || !to) { Alert.alert('', '기준일자를 입력하세요.'); return; }
   AjaxUtil.getAsyncData(API, {indate: fr.replace(/-/g, '').slice(0, 4) + '0000', frdate: fr, todate: to, acccd: o.acccd,
    mssec: $c.find('.acd-ms').val(), busipur: $c.find('.acd-bp').val(), tiosec: $c.find('.acd-io').val(), src: ''}, res => {
    if (res && res.success === false) { Alert.alert('', res.message); return; }
    const m = new Map();
    ((res && res.data) || []).forEach(r => {
     // 원본 GROUP BY acccd, accnm, it1cd, it1nm : 항 이름은 세입 · 세출(tiosec)마다 달라서
     //  같은 항 코드라도 이름이 다르면(또는 이름이 없으면) 따로 한 줄
     const cd = String(r.it1cd || '').trim(), nm = String(r.it1nm || '').trim(), k = cd + '\u0001' + nm;
     if (!m.has(k)) m.set(k, {acccd: r.acccd, accnm: r.accnm, it1cd: cd, it1nm: nm, dramt: 0, cramt: 0});
     const x = m.get(k); x.dramt += num(r.dramt); x.cramt += num(r.cramt);
    });
    g.setData([...m.values()].sort((a, b) => a.it1cd.localeCompare(b.it1cd)));   // 원본 Sort : acccd, it1cd (같은 코드끼리는 조회 순서 그대로)
   });
  };
  const fillMs = list => list.forEach(x => $c.find('.acd-ms').append($('<option>').val(x.value).text(x.text)));
  if (mssecList) fillMs(mssecList);
  else AjaxUtil.getAsyncData('/api/account_management/slip_entry/mssec', {}, res => { mssecList = (res && res.data) || []; fillMs(mssecList); });
  $c.find('.acd-q').on('click', query);
  $c.find('.acd-ms, .acd-io, .acd-bp').on('change', query);
  $c.find('.acd-x').on('click', () => g.exportXlsx('항별합계_' + String(o.accnm || o.acccd).trim()));
  $c.find('.acd-close').on('click', () => { if (itemPop) { itemPop.close(); itemPop = null; } });
  query();
 }

 /** 원본 w_book22_pop02 : 상세보기선택 — 항별조회('0' → pop03) / 전표상세조회('1' → pop) */
 function choose(o) {
  const $c = $(`<div class="content_wrap popup" style="padding:10px 12px;display:flex;flex-direction:column;gap:10px">
    <div style="text-align:center;font-weight:700;padding:8px;background:#8f949b;color:#fff">상세보기선택</div>
    <div style="display:flex;gap:6px">
     <button type="button" class="btn btn-delete c-0" style="flex:1;height:36px">항별조회</button>
     <button type="button" class="btn btn-delete c-1" style="flex:1;height:36px">전표상세조회</button>
    </div>
    <div style="text-align:right"><button type="button" class="btn btn-delete c-x">닫기</button></div>
   </div>`);
  const pp = new PopupDraggable(String(o.accnm || '').trim() || '상세보기선택');
  pp.open({width: 300, height: 190, $content: $c});
  $c.find('.c-0').on('click', () => { pp.close(); openItems(o); });
  $c.find('.c-1').on('click', () => { pp.close(); open(o); });
  $c.find('.c-x').on('click', () => pp.close());
 }

 global.AccDetailPopup = {open, openItems, choose};
})(window);
