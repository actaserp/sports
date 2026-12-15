package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 사업구분별운영성과표 (원본 w_book29 / dw_1 = d_book29)
 *
 *  dw_1 은 DB 에서 조회하지 않고 스크립트가 줄을 하나씩 만든다 (Reset → InsertRow).
 *  웹도 같은 순서로 줄을 만들어 PB 와 줄 순서 · 숫자가 같게 했다.
 *
 *  칸 : formnm 과목 | totnamt 통합(당기) | ndramt 공익목적사업(당기) | ncramt 기타사업(당기)
 *                   | totbamt 통합(전기) | bdramt 공익목적사업(전기) | bcramt 기타사업(전기)
 *       ※ ndramt / ncramt 는 차변 · 대변 뜻이 아니다 (공익 · 기타 칸 이름)
 *
 *  ue_retrieve
 *   1) ds_book25_son_tot (당기 + 전기 전표) → 줄 틀
 *        수익(5xxx) : 재원(mssecnm)이 바뀔 때마다 「n. ○○  수익」 소제목(500A ~ 500J, acclv 1) + 계정 줄(acclv 2)
 *        비용(7xxx) : 첫 비용 줄 앞에 「사 업 비 용」(700, acclv 0) + 계정 줄(uacccd 700A, acclv 1)
 *      「사 업 수 익」(500) 추가 후 uacccd, acccd 순 정렬
 *   2) ds_book25_son '%' 당기 → totnamt   (수익 : a_cramt, 0 이면 a_dramt / 비용 : b_dramt − b_cramt)
 *   3) wf_retrieve  ds_book25_son '%' 전기 → totbamt
 *   4) wf_levelamt('A') → 소제목 합계
 *   5) 사업수익(500) · 사업비용(700) 합계, 사업이익(800A)
 *   6) d_book22_son → 사업외수익(810A, 81xx : bcramt) · 사업외비용(830A, 83xx : ndramt), 당기순이익(900A)
 *   7) wf_gong() 공익 칸 : ds_book25_son / d_book22_son  busipur LIKE '1%'   (고유목적)
 *   8) wf_gita() 기타 칸 : ds_book25_son2 / d_book22_son2 busipur <> '1'      (수익 + 공통)
 *
 *  ※ 원본 버그 (PB 와 숫자를 맞추려고 그대로 옮김) ─────────────────────────────────────
 *  [1] 사업외수익 · 사업외비용 당기 금액이 전기 자료로 채워진다
 *      ue_retrieve : dw_4 에 당기 d_book22_son 을 조회해 놓고, wf_retrieve() 가 같은 dw_4 를 전기로 다시 조회한다.
 *      그 뒤 당기 81/83 반복문은 「당기 건수」만큼 dw_4(= 전기 자료)를 읽는다.
 *      wf_gong / wf_gita 도 같다 (wf_gong_jun / wf_gita_jun 이 dw_4 를 전기로 다시 조회).
 *      → 당기 사업외수익 · 비용 칸에 전기 금액이 나오고, 당기와 전기 건수가 다르면 줄이 빠지거나 남는다.
 *  [2] 공익 · 기타의 사업외수익 · 비용 줄이 중복으로 생긴다
 *      wf_gong / wf_gita 는 81/83 줄을 Find 없이 InsertRow 로 새로 만든다 → 당기순이익 아래에 같은 과목 줄이 또 붙는다.
 *  [3] 전기에만 있는 81/83 계정은 맨 아래(사업외비용 다음 등)에 붙는다. 83 의 번호는 당기 번호에 이어서 매긴다.
 *  [4] 공익 · 기타 전기 사업외수익 · 비용은 인자 '%' 로 조회한다
 *      공익(d_book22_son  busipur LIKE '%%') · 기타(d_book22_son2 busipur <> '%') 모두 사업구분 전체 = 통합 금액
 *  [5] 공익 · 기타 전기 사업수익 합계(idNamt) : 계정마다 idNamt = 금액 으로 덮어쓴 뒤 + a_cramt
 *      → 합계가 아니라 「마지막 계정 금액 + 그 계정 a_cramt」. 전기 사업이익 · 당기순이익도 틀어진다.
 *      (통합 wf_retrieve 는 바르게 누적)
 *  [6] wf_gong_jun 은 idNamt · idBamt 를 0 으로 만들지 않는다 → 공익 전기 사업비용(700)에 통합 전기 사업비용이 더해진다.
 *      (wf_gita_jun 은 0 으로 시작)
 *  [7] 사업수익 합계(ld_namt)는 a_cramt 만 더한다. 칸에는 a_cramt 가 0 이면 a_dramt 를 넣으므로 칸 합과 다를 수 있다.
 *  [8] wf_levelamt : 상위 계정을 못 찾은 줄은 앞 줄의 ls_uacccd2 를 그대로 써서 엉뚱한 줄에 더한다.
 *      (사업수익 · 사업비용 합계는 뒤에서 다시 덮어써서 화면 영향은 거의 없음)
 *  [9] 공익 칸은 함수 호출 순서에 기댄다 : wf_gong 은 DataObject 를 지정하지 않아 ue_retrieve 가 남긴
 *      ds_book25_son(LIKE) 을 쓰고, wf_gita 가 son2(<>) 로 바꾼다. 순서를 바꾸면 결과가 바뀐다. (웹은 명시적으로 지정)
 *  [10] DW 공통 (ds_book25_son · son2 · son_tot)
 *      · 수익 쪽 B.spjangcd = B.spjangcd (항상 참, 원래 A.spjangcd = B.spjangcd) → 매핑표 사업장이 여럿이면 중복 합산
 *      · 수익 쪽은 it2cd 연결이 없다 (비용 쪽은 있음)
 *      · 결산 대체전표(iwolflag) 를 빼지 않는다 → 결산 전표처리 후 12/31 까지 보면 비용이 상계된다
 *      · mssecnm 하위조회에 custcd 조건 없음
 *  [11] d_book22_son2 의 기초잔액(연도0000)에는 사업구분 조건이 없다 → 기타 칸에도 기초가 들어간다
 *  [12] 재원이 10개를 넘으면 원본은 배열(ls_Step) 범위 오류로 멈춘다 → 웹은 안내 메시지
 *  [13] nfrdate(dw_cdt) 는 당기일자와 같은 날로 들어가지만 조회에는 연도만 쓴다 (영향 없음)
 *  ────────────────────────────────────────────────────────────────────────────────
 *  TODO : SQL 에 ORDER BY 가 없어 줄 순서는 DW 정렬 설정을 따른다. 정렬 설정 확인 후 맞출 것
 *         (지금은 son_tot : mssec, acccd / son : acccd, mssec / d_book22 : acccd)
 */
@Slf4j
@Service
public class OperatingBizService {

	@Autowired
	SqlRunner sqlRunner;

	private static final String[] STEP = {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J"};
	private static final String[] AMT = {"totnamt", "ndramt", "ncramt", "totbamt", "bdramt", "bcramt"};

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String sn(Object o) { return o == null ? null : String.valueOf(o).trim(); }   // null 유지
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}
	private static boolean left(String v, String p) { return v != null && v.startsWith(p); }
	private static boolean isNumber(String v) { return v != null && v.matches("[+-]?\\d+(\\.\\d+)?"); }

	/** 조회 한 번의 상태 (PB 인스턴스 변수 idNamt / idBamt, dw_1 · dw_3 · dw_4) */
	private class Ctx {
		String custcd, spjangcd, ntodate, btodate;
		final List<Map<String, Object>> dw1 = new ArrayList<>();
		List<Map<String, Object>> dw3 = new ArrayList<>(), dw4 = new ArrayList<>();
		long idNamt, idBamt;

		String nfr() { return ntodate.substring(0, 4) + "0101"; }
		String bfr() { return btodate.substring(0, 4) + "0101"; }

		/** dw_1.InsertRow(0) */
		Map<String, Object> insert() {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("acccd", null); m.put("acclv", null); m.put("uacccd", null); m.put("mssec", null); m.put("formnm", null);
			for (String k : AMT) m.put(k, null);
			dw1.add(m);
			return m;
		}
		int insertIdx() { insert(); return dw1.size() - 1; }
		/** dw_1.Find("acccd = '..'") : 0-based, 없으면 -1 (null 식은 못 찾음) */
		int find(String acccd) {
			if (acccd == null) return -1;
			for (int i = 0; i < dw1.size(); i++) if (acccd.equals(dw1.get(i).get("acccd"))) return i;
			return -1;
		}
		int find(String acccd, String mssec) {
			if (acccd == null || mssec == null) return -1;
			for (int i = 0; i < dw1.size(); i++) {
				Map<String, Object> m = dw1.get(i);
				if (acccd.equals(m.get("acccd")) && mssec.equals(m.get("mssec"))) return i;
			}
			return -1;
		}
		/** SetItem : 행 번호 0(못 찾음)이면 아무 일 없음 */
		void set(int row, String col, Object v) { if (row >= 0 && row < dw1.size()) dw1.get(row).put(col, v); }

		List<Map<String, Object>> son(boolean ne, String fr, String to, String busipur) {
			return sqlRunner.getRows((ne ? SQL_SON2 : SQL_SON), p(fr, to).addValue("busipur", busipur));
		}
		List<Map<String, Object>> d22(boolean ne, String fr, String to, String busipur) {
			return sqlRunner.getRows((ne ? SQL_D22_SON2 : SQL_D22_SON), p(fr, to).addValue("busipur", busipur));
		}
		MapSqlParameterSource p(String fr, String to) {
			return new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd)
				.addValue("nfrdate", fr).addValue("ntodate", to);
		}
	}

	public Map<String, Object> read(String ntodateIn, String btodateIn) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRows("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd)).stream().findFirst().orElse(null);
		Ctx c = new Ctx();
		c.custcd = b == null ? "" : s(b.get("custcd"));
		c.spjangcd = spjangcd;
		c.ntodate = digits(ntodateIn);
		c.btodate = digits(btodateIn);
		if (c.ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (c.btodate.length() != 8) throw new IllegalArgumentException("전기일자를 입력하세요.");

		ueRetrieve(c);

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("ntodate", c.ntodate); out.put("btodate", c.btodate);
		out.put("nterm", term(c.custcd, c.ntodate)); out.put("bterm", term(c.custcd, c.btodate));
		out.put("rows", c.dw1);
		return out;
	}

	// ───────────────────────────── ue_retrieve ─────────────────────────────
	private void ueRetrieve(Ctx c) {
		// 1) 줄 틀 : ds_book25_son_tot (당기 1/1 ~ 당기일자, 전기 1/1 ~ 전기일자)
		List<Map<String, Object>> tot = sqlRunner.getRows(SQL_SON_TOT, c.p(c.nfr(), c.ntodate)
			.addValue("bfrdate", c.bfr()).addValue("btodate", c.btodate));
		int cnt1 = 0;
		String tmpMsnm = "", tmpAcc = "";
		for (Map<String, Object> r : tot) {
			String msnm = sn(r.get("mssecnm")), acc = s(r.get("acccd")), ms = sn(r.get("mssec"));
			// 재원 : PB 는 null 과 비교하면 거짓
			if (msnm != null && tmpMsnm != null && !msnm.equals(tmpMsnm) && left(acc, "5")) {
				cnt1++;
				if (cnt1 > STEP.length) throw new IllegalStateException("재원이 10개를 넘어 표를 만들 수 없습니다. (원본도 오류)");
				Map<String, Object> m = c.insert();
				m.put("formnm", "    " + cnt1 + ". " + msnm + "  수익");
				m.put("acccd", "500" + STEP[cnt1 - 1]);
				m.put("uacccd", "500" + STEP[cnt1 - 1]);
				m.put("acclv", 1);
			} else if ((left(tmpAcc, "5") || "".equals(tmpAcc)) && left(acc, "7")) {
				Map<String, Object> m = c.insert();
				m.put("formnm", "사 업 비 용");
				m.put("acccd", "700"); m.put("uacccd", "700"); m.put("acclv", 0);
			}
			if (left(acc, "5")) {
				String u = cnt1 == 0 ? null : "500" + STEP[cnt1 - 1];
				Map<String, Object> m = c.insert();
				m.put("formnm", "       " + s(r.get("formnm")));
				m.put("acccd", acc); m.put("mssec", ms); m.put("uacccd", u); m.put("acclv", 2);
			} else if (left(acc, "7")) {
				Map<String, Object> m = c.insert();
				m.put("formnm", "       " + s(r.get("formnm")));
				m.put("acccd", acc);
				m.put("totnamt", 0L);   // 원본 : 이 시점 ll_tdramt(초기값 0)을 넣는다
				m.put("mssec", ms); m.put("uacccd", "700A"); m.put("acclv", 1);
			}
			tmpMsnm = msnm; tmpAcc = acc;
		}

		// 당기 사업외수익 · 비용 (d_book22_son '%')
		c.dw4 = c.d22(false, c.nfr(), c.ntodate, "%");
		int cnt2 = c.dw4.size();

		Map<String, Object> top = c.insert();
		top.put("formnm", "사 업 수 익"); top.put("acccd", "500"); top.put("uacccd", "500"); top.put("acclv", 0);

		// SetSort("uacccd A, acccd A")
		Comparator<Map<String, Object>> cmp = Comparator.comparing((Map<String, Object> m) -> s(m.get("uacccd")))
			.thenComparing(m -> s(m.get("acccd")));
		c.dw1.sort(cmp);

		// 2) 당기 통합 (ds_book25_son '%')
		c.dw3 = c.son(false, c.nfr(), c.ntodate, "%");
		long namt = 0, bamt = 0;
		for (Map<String, Object> r : c.dw3) {
			String acc = s(r.get("acccd")), ms = sn(r.get("mssec"));
			if (left(acc, "5")) {
				int row = c.find(acc, ms);
				c.set(row, "totnamt", n(r.get("a_cramt")) != 0 ? n(r.get("a_cramt")) : n(r.get("a_dramt")));
				namt += n(r.get("a_cramt"));   // 버그 [7]
			} else if (left(acc, "7")) {
				long td = n(r.get("b_dramt")) - n(r.get("b_cramt"));
				if (td != 0) {
					int row = c.find(acc, ms);
					if (row < 0) continue;
					c.set(row, "totnamt", td);
					bamt += td;
				}
			}
		}
		int g1 = c.find("500"), g2 = c.find("700");

		wfRetrieve(c);      // 3) 전기 통합 — dw_4 를 전기로 다시 조회 (버그 [1])
		levelamt(c, "totnamt", "totbamt");

		c.set(g1, "totnamt", namt); c.set(g1, "totbamt", c.idNamt);
		c.set(g2, "totnamt", bamt); c.set(g2, "totbamt", c.idBamt);

		tail(c, "totnamt", "totbamt", namt - bamt, c.idNamt - c.idBamt, cnt2, true, false);

		wfGongGita(c, false);   // 공익
		wfGongGita(c, true);    // 기타
	}

	/**
	 * 사업이익 ~ 당기순이익 (ue_retrieve 뒷부분 / wf_gong · wf_gita 뒷부분 공통)
	 *  insertTotals : ue_retrieve 는 800A · 810A · 830A · 900A 줄을 새로 만들고, wf_gong · wf_gita 는 Find 로 찾는다
	 *  ne : d_book22_son2 사용 여부 (wf_gita). 전기 사업외 조회 인자는 원본 모두 '%'
	 */
	private void tail(Ctx c, String colN, String colB, long amt1, long amt2, int cnt2, boolean insertTotals, boolean ne) {
		int row;
		// 사업이익
		row = insertTotals ? c.insertIdx() : c.find("800A");
		c.set(row, "formnm", "사 업 이 익"); c.set(row, "acccd", "800A"); c.set(row, "acclv", 0);
		c.set(row, colN, amt1); c.set(row, colB, amt2);

		// 사업외수익 (당기) — 버그 [1] : dw_4 에는 지금 전기 자료가 들어 있고, 당기 건수(cnt2)만큼 읽는다
		int g3 = insertTotals ? c.insertIdx() : c.find("810A");
		if (insertTotals || ne) {   // wf_gong 은 810A 줄 값을 다시 넣지 않는다
			c.set(g3, "formnm", "사 업 외 수 익"); c.set(g3, "acccd", "810A"); c.set(g3, "acclv", 0);
			c.set(g3, colN, 0L); c.set(g3, colB, 0L);
		}
		long namt = 0; int cnt3 = 1;
		for (int i = 0; i < cnt2; i++) {
			Map<String, Object> r = i < c.dw4.size() ? c.dw4.get(i) : null;   // 범위 밖은 null → 건너뜀
			String acc = r == null ? null : sn(r.get("acccd"));
			if (left(acc, "81")) {
				Map<String, Object> m = c.insert();   // 버그 [2] : wf_gong · wf_gita 에서도 새 줄
				m.put("formnm", "    " + cnt3 + ". " + s(r.get("formnm")));
				m.put("acccd", acc); m.put(colN, n(r.get("bcramt"))); m.put("uacccd", "810A"); m.put("acclv", 1);
				namt += n(r.get("bcramt"));
				cnt3++;
			}
		}
		c.set(g3, colN, namt);
		amt1 += namt;

		// 사업외비용 (당기)
		int g4 = insertTotals ? c.insertIdx() : c.find("830A");
		if (insertTotals || ne) {
			c.set(g4, "formnm", "사 업 외 비 용"); c.set(g4, "acccd", "830A"); c.set(g4, "acclv", 0);
			c.set(g4, colN, 0L);
		}
		int cnt4 = 1; long bamt = 0;
		for (int i = 0; i < cnt2; i++) {
			Map<String, Object> r = i < c.dw4.size() ? c.dw4.get(i) : null;
			String acc = r == null ? null : sn(r.get("acccd"));
			if (left(acc, "83")) {
				Map<String, Object> m = c.insert();
				m.put("formnm", "    " + cnt4 + ". " + s(r.get("formnm")));
				m.put("acccd", acc); m.put(colN, n(r.get("ndramt"))); m.put("uacccd", "830A"); m.put("acclv", 1);
				bamt += n(r.get("ndramt"));
				cnt4++;
			}
		}
		c.set(g4, colN, bamt);
		amt1 -= bamt;

		// 전기 사업외수익 · 비용 — 인자 '%' (버그 [4])
		namt = 0; cnt3 = 1;
		c.dw4 = c.d22(ne, c.bfr(), c.btodate, "%");
		for (Map<String, Object> r : c.dw4) {
			String acc = sn(r.get("acccd"));
			if (left(acc, "81")) {
				int f = c.find(acc);
				if (f < 0) {   // 버그 [3]
					Map<String, Object> m = c.insert();
					m.put("formnm", "    " + cnt3 + ". " + s(r.get("formnm")));
					m.put("acccd", acc); m.put("uacccd", "810A"); m.put("acclv", 1);
					f = c.dw1.size() - 1;
				}
				c.set(f, colB, n(r.get("bcramt")));
				namt += n(r.get("bcramt"));
				cnt3++;
			}
		}
		c.set(g3, colB, namt);
		amt2 += namt;
		bamt = 0;
		for (Map<String, Object> r : c.dw4) {
			String acc = sn(r.get("acccd"));
			if (left(acc, "83")) {
				int f = c.find(acc);
				if (f < 0) {   // 번호는 당기 번호(cnt4)에 이어서
					Map<String, Object> m = c.insert();
					m.put("formnm", "    " + cnt4 + ". " + s(r.get("formnm")));
					m.put("acccd", acc); m.put("uacccd", "830A"); m.put("acclv", 1);
					f = c.dw1.size() - 1;
				}
				c.set(f, colB, n(r.get("ndramt")));
				bamt += n(r.get("ndramt"));
				cnt4++;
			}
		}
		c.set(g4, colB, bamt);
		amt2 -= bamt;

		// 당기순이익
		row = insertTotals ? c.insertIdx() : c.find("900A");
		c.set(row, "formnm", "당 기 순 이 익"); c.set(row, "acccd", "900A"); c.set(row, "acclv", 0);
		c.set(row, colN, amt1); c.set(row, colB, amt2);
	}

	/** wf_retrieve : 전기 통합 (ds_book25_son '%') → totbamt, idNamt · idBamt */
	private void wfRetrieve(Ctx c) {
		c.idNamt = 0; c.idBamt = 0;
		c.dw3 = c.son(false, c.bfr(), c.btodate, "%");
		if (c.dw3.isEmpty()) return;
		c.dw4 = c.d22(false, c.bfr(), c.btodate, "%");   // 버그 [1] : 당기 dw_4 를 덮어씀
		for (Map<String, Object> r : c.dw3) {
			String acc = s(r.get("acccd")), ms = sn(r.get("mssec"));
			if (left(acc, "5")) {
				int row = c.find(acc, ms);
				if (row < 0) continue;
				c.set(row, "totbamt", n(r.get("a_cramt")) != 0 ? n(r.get("a_cramt")) : n(r.get("a_dramt")));
				c.idNamt += n(r.get("a_cramt"));
			} else if (left(acc, "7")) {
				long td = n(r.get("b_dramt")) - n(r.get("b_cramt"));
				if (td != 0) {
					int row = c.find(acc, ms);
					if (row < 0) continue;
					c.set(row, "totbamt", td);
					c.idBamt += td;
				}
			}
		}
	}

	/**
	 * wf_gong (gita = false) : 공익 칸 ndramt · bdramt — ds_book25_son / d_book22_son, busipur LIKE '1%'
	 * wf_gita (gita = true)  : 기타 칸 ncramt · bcramt — ds_book25_son2 / d_book22_son2, busipur <> '1'
	 */
	private void wfGongGita(Ctx c, boolean gita) {
		String colN = gita ? "ncramt" : "ndramt", colB = gita ? "bcramt" : "bdramt";
		c.dw3 = c.son(gita, c.nfr(), c.ntodate, "1");
		if (c.dw3.isEmpty()) return;
		c.dw4 = c.d22(gita, c.nfr(), c.ntodate, "1");
		int cnt2 = c.dw4.size();

		long namt = 0, bamt = 0;
		for (Map<String, Object> r : c.dw3) {
			String acc = s(r.get("acccd")), ms = sn(r.get("mssec"));
			if (left(acc, "5")) {
				int row = c.find(acc, ms);
				c.set(row, colN, n(r.get("a_cramt")) != 0 ? n(r.get("a_cramt")) : n(r.get("a_dramt")));
				namt += n(r.get("a_cramt"));
			} else if (left(acc, "7")) {
				long td = n(r.get("b_dramt")) - n(r.get("b_cramt"));
				if (td != 0) {
					int row = c.find(acc, ms);
					if (row < 0) continue;
					c.set(row, colN, td);
					bamt += td;
				}
			}
		}
		int g1 = c.find("500"), g2 = c.find("700");

		jun(c, gita, colB);
		levelamt(c, colN, colB);

		c.set(g1, colN, namt); c.set(g1, colB, c.idNamt);
		c.set(g2, colN, bamt); c.set(g2, colB, c.idBamt);

		tail(c, colN, colB, namt - bamt, c.idNamt - c.idBamt, cnt2, false, gita);
	}

	/** wf_gong_jun / wf_gita_jun : 전기 공익 · 기타 */
	private void jun(Ctx c, boolean gita, String colB) {
		if (gita) {   // wf_gita_jun 만 DataObject 를 다시 지정(→ dw_4 비움) 하고 0 으로 시작. wf_gong_jun 은 안 함 (버그 [6])
			c.dw4 = new ArrayList<>();
			c.idNamt = 0; c.idBamt = 0;
		}
		c.dw3 = c.son(gita, c.bfr(), c.btodate, "1");
		if (c.dw3.isEmpty()) return;
		c.dw4 = c.d22(gita, c.bfr(), c.btodate, "1");   // 버그 [1]
		for (Map<String, Object> r : c.dw3) {
			String acc = s(r.get("acccd")), ms = sn(r.get("mssec"));
			if (left(acc, "5")) {
				int row = c.find(acc, ms);
				if (row < 0) continue;
				long v = n(r.get("a_cramt")) != 0 ? n(r.get("a_cramt")) : n(r.get("a_dramt"));
				c.set(row, colB, v);
				c.idNamt = v;                         // 버그 [5] : 덮어씀
				c.idNamt = c.idNamt + n(r.get("a_cramt"));
			} else if (left(acc, "7")) {
				long td = n(r.get("b_dramt")) - n(r.get("b_cramt"));
				if (td != 0) {
					int row = c.find(acc, ms);
					if (row < 0) continue;
					c.set(row, colB, td);
					c.idBamt += td;
				}
			}
		}
	}

	/** wf_levelamt : 상위 계정(uacccd) 과 그 위 계정에 더한다. ls_uacccd2 는 줄이 바뀌어도 남는다 (버그 [8]) */
	private void levelamt(Ctx c, String colN, String colB) {
		int rcnt = c.dw1.size();
		String u2 = "";
		for (int i = 0; i < rcnt; i++) {
			Map<String, Object> m = c.dw1.get(i);
			long tn = n(m.get(colN)), tb = n(m.get(colB));
			String acc = sn(m.get("acccd"));
			Integer aclv = m.get("acclv") == null ? null : ((Number) m.get("acclv")).intValue();
			if (tn == 0 && tb == 0 && isNumber(acc) && aclv != null && aclv > 1) continue;
			String u = sn(m.get("uacccd"));
			if (u == null) u = "";
			int f = c.find(u);
			if (f >= 0) {
				Map<String, Object> p = c.dw1.get(f);
				aclv = p.get("acclv") == null ? null : ((Number) p.get("acclv")).intValue();
				p.put(colN, n(p.get(colN)) + tn);
				p.put(colB, n(p.get(colB)) + tb);
				u2 = sn(p.get("uacccd"));
				if (aclv != null && aclv == 1) {
					if (left(acc, "5")) u2 = "500";
					if (left(acc, "7")) u2 = "700";
				}
			}
			f = c.find(u2);
			if (f >= 0) {
				Map<String, Object> p = c.dw1.get(f);
				p.put(colN, n(p.get(colN)) + tn);
				p.put(colB, n(p.get(colB)) + tb);
			}
		}
	}

	private String term(String custcd, String ymd) {   // gf_get_term
		try {
			Map<String, Object> r = sqlRunner.getRows(
				"SELECT TOP 1 term FROM TB_AC020 WHERE custcd = :c AND :d BETWEEN frdate AND todate ORDER BY frdate DESC",
				new MapSqlParameterSource().addValue("c", custcd).addValue("d", ymd)).stream().findFirst().orElse(null);
			return r == null || r.get("term") == null ? "" : String.valueOf(r.get("term")).trim();
		} catch (Exception e) { return ""; }
	}

	// ───────────────────────────── SQL (원본 DW) ─────────────────────────────

	/** ds_book25_son / son2 공통 몸통. {BP} = 사업구분 조건 */
	private static final String SON_BODY = """
		SELECT Z.mssecnm, Z.mssec, Z.formnm, Z.acccd,
		       SUM(Z.a_dramt) AS a_dramt, SUM(Z.a_cramt) AS a_cramt, SUM(Z.b_dramt) AS b_dramt, SUM(Z.b_cramt) AS b_cramt
		  FROM (
		    SELECT (SELECT mssecnm FROM tb_x0005 WHERE mssec = A.mssec) AS mssecnm, A.mssec, D.formnm, B.acccd,
		           SUM(A.dramt) AS a_dramt, SUM(A.cramt) AS a_cramt, 0 AS b_dramt, 0 AS b_cramt
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd
		       AND B.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '5'
		       AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		       AND C.busipur {BP}
		     GROUP BY B.acccd, D.formnm, A.mssec
		    UNION ALL
		    SELECT '' AS mssecnm, '999' AS mssec, D.formnm, B.acccd,
		           0 AS a_dramt, 0 AS a_cramt, SUM(A.dramt) AS b_dramt, SUM(A.cramt) AS b_cramt
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd AND A.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND A.it2cd = B.it2cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '7'
		       AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		       AND C.busipur {BP}
		     GROUP BY B.acccd, D.formnm
		  ) Z
		 GROUP BY Z.acccd, Z.formnm, Z.mssec, Z.mssecnm
		 ORDER BY Z.acccd, Z.mssec
		""";
	/** ds_book25_son : busipur LIKE 인자 + '%' */
	private static final String SQL_SON = SON_BODY.replace("{BP}", "LIKE :busipur + '%'");
	/** ds_book25_son2 : busipur <> 인자 */
	private static final String SQL_SON2 = SON_BODY.replace("{BP}", "<> :busipur");

	/** ds_book25_son_tot : 사업구분 조건 없이 당기 + 전기 */
	private static final String SQL_SON_TOT = """
		SELECT Z.mssecnm, Z.mssec, Z.formnm, Z.acccd,
		       SUM(Z.a_dramt) AS a_dramt, SUM(Z.a_cramt) AS a_cramt, SUM(Z.b_dramt) AS b_dramt, SUM(Z.b_cramt) AS b_cramt
		  FROM (
		    SELECT (SELECT mssecnm FROM tb_x0005 WHERE mssec = A.mssec) AS mssecnm, A.mssec, D.formnm, B.acccd,
		           SUM(A.dramt) AS a_dramt, SUM(A.cramt) AS a_cramt, 0 AS b_dramt, 0 AS b_cramt
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd AND B.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '5' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		     GROUP BY B.acccd, D.formnm, A.mssec
		    UNION ALL
		    SELECT '' AS mssecnm, '999' AS mssec, D.formnm, B.acccd, 0, 0, SUM(A.dramt), SUM(A.cramt)
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd AND A.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND A.it2cd = B.it2cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '7' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		     GROUP BY B.acccd, D.formnm
		    UNION ALL
		    SELECT (SELECT mssecnm FROM tb_x0005 WHERE mssec = A.mssec) AS mssecnm, A.mssec, D.formnm, B.acccd,
		           SUM(A.dramt), SUM(A.cramt), 0, 0
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd AND B.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '5' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :bfrdate AND :btodate
		     GROUP BY B.acccd, D.formnm, A.mssec
		    UNION ALL
		    SELECT '' AS mssecnm, '999' AS mssec, D.formnm, B.acccd, 0, 0, SUM(A.dramt), SUM(A.cramt)
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D, TB_AA009 C
		     WHERE A.custcd = C.custcd AND A.spjangcd = C.spjangcd AND A.spdate = C.spdate AND A.spnum = C.spnum
		       AND A.custcd = B.custcd AND A.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND A.it2cd = B.it2cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '7' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :bfrdate AND :btodate
		     GROUP BY B.acccd, D.formnm
		  ) Z
		 GROUP BY Z.acccd, Z.formnm, Z.mssec, Z.mssecnm
		 ORDER BY Z.mssec, Z.acccd
		""";

	/** d_book22_son / son2 공통. {BP} = 전표 사업구분 조건 (기초 TB_AB001 에는 조건 없음 : 버그 [11]) */
	private static final String D22_BODY = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		       SUM(A.ndramt) AS ndramt, SUM(A.ncramt) AS ncramt, SUM(A.bdramt) AS bdramt, SUM(A.bcramt) AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt, B.dramt AS ncramt, B.cramt AS bdramt,
		           CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		      FROM TB_AC001 A WITH (NOLOCK), TB_AB001 B WITH (NOLOCK)
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd
		       AND B.custcd = :custcd AND B.spjangcd LIKE :spjangcd + '%'
		       AND B.yymmdd BETWEEN :nfrdate AND :ntodate
		       AND B.acccd NOT IN ('9500') AND A.spyn = '0'
		  ) A
		 WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		UNION ALL
		SELECT Z.acccd, Z.acclv, Z.drcr, Z.spyn, Z.cacccd, Z.formnm, Z.uacccd,
		       SUM(Z.ndramt), SUM(Z.ncramt), SUM(Z.bdramt), SUM(Z.bcramt)
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           SUM(A.ndramt) AS ndramt, SUM(A.ncramt) AS ncramt, SUM(A.bdramt) AS bdramt, SUM(A.bcramt) AS bcramt
		      FROM (
		        SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		               CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt, B.dramt AS ncramt, B.cramt AS bdramt,
		               CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		          FROM TB_AC001 A WITH (NOLOCK), TB_AB001 B WITH (NOLOCK)
		         WHERE A.custcd = B.custcd AND A.acccd = B.acccd
		           AND B.custcd = :custcd AND B.spjangcd LIKE :spjangcd + '%'
		           AND B.yymmdd = LEFT(:nfrdate, 4) + '0000'
		           AND B.acccd NOT IN ('9500') AND A.spyn = '1'
		      ) A
		     WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           SUM(A.ndramt), SUM(A.ncramt), SUM(A.bdramt), SUM(A.bcramt)
		      FROM (
		        SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		               CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt, B.dramt AS ncramt, B.cramt AS bdramt,
		               CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		          FROM TB_AC001 A WITH (NOLOCK), TB_AA010 B WITH (NOLOCK), TB_AA009 C WITH (NOLOCK)
		         WHERE B.custcd = C.custcd AND B.spjangcd = C.spjangcd AND B.spdate = C.spdate AND B.spnum = C.spnum
		           AND A.custcd = B.custcd AND A.acccd = B.acccd
		           AND B.custcd = :custcd AND B.spjangcd LIKE :spjangcd + '%'
		           AND B.spdate BETWEEN :nfrdate AND :ntodate
		           AND B.acccd NOT IN ('9500') AND A.spyn = '1'
		           AND (B.iwolflag <> '1' OR B.iwolflag IS NULL OR LEN(B.iwolflag) = 0 OR B.iwolflag = '0')
		           AND C.busipur {BP}
		      ) A
		     WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		  ) Z
		 GROUP BY Z.acccd, Z.acclv, Z.drcr, Z.spyn, Z.cacccd, Z.formnm, Z.uacccd
		 ORDER BY 1
		""";
	private static final String SQL_D22_SON = D22_BODY.replace("{BP}", "LIKE :busipur + '%'");
	private static final String SQL_D22_SON2 = D22_BODY.replace("{BP}", "<> :busipur");
}
