package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/**
 * 이월자료생성 (원본 w_geolsan004 / d_geolsan004_head · _01 · _02 · _03 · _05 · _06 · _07)
 *  기준년도(fyy) 의 재무상태표 계정(0001 ~ 3999) 잔액을 다음 해 기초(연도0000 / 연도00, iweol_gubun '02')로 넣는다.
 *
 *  wf_key : is_yyyy = 기준년도, is_yyyy1 = 다음 해, 기초 = 다음해 + '0000' (tb_ab001) / + '00' (그 밖)
 *  조회조건(flag1) : 1 계정 _01 (tb_ab002) · 2 거래처 _02 (tb_ab010) · 3 부서 _03 (tb_ab011) · 4 계좌 _05 (tb_ab015)
 *                     · 5 카드 _06 (tb_ab016) · 6 목별 _07 (tb_ab017)
 *
 *  이월생성 (pb_1)
 *   - 기준년도 1 ~ 12월 모두 마감(tb_aa050 endyn 'Y') 이어야
 *   - 앞 연도 이월 누락 검사 · wf_chk_after_iweol('iweol') : 다음 해 기초에 금액 있는 자료가 있으면 막음 · wf_chk_iweol : 기준년도 자료
 *   - 체크별 INSERT … SELECT (원본 SQL 그대로, 열 이름 없이 테이블 열 순서대로) — 한 트랜잭션
 *  이월취소 (pb_2)
 *   - 기준년도 1 ~ 12월 모두 마감 해제(N) 여야 · 뒤 연도부터 거꾸로 (오늘 기준 작년 ~ 기준년도 + 1)
 *   - wf_delete_iweol : 다음 해 기초를 이월구분 없이 통째로 삭제 (사용자 결정 2026-12-17 : PB 와 같게)
 *  저장 (pb_3, 조회조건 1) : 계정 기초를 고유목적(busipur 1) · 수익사업(busipur 2) 으로 나눠 tb_ab002busi
 *   - 계정 줄 '01' (사용자 입력), 상위 계정 합계 '02' (wf_levelup). 저장마다 '02' 를 지우고 다시 쌓는다
 *
 *  ※ 원본과 다른 점 ─────────────────────────────────────────────────────────────
 *   · open 의 ALTER TABLE (tb_ab002 · tb_ab016 accnm · cardnm 길이) 는 운영 DB 에 이미 적용돼 있어 넣지 않음
 *   · tb_ab002busi 조회 · 삭제, wf_levelup 의 tb_ac001 조회에 업체(custcd) · 사업장(spjangcd) 조건을 넣음
 *     (원본은 없어 한 DB 에 업체 · 사업장이 여럿이면 다른 업체 자료를 지우거나 엉뚱한 상위 계정을 따라간다)
 *   · 목별(6) 의 목록 직접 저장(dw_1.Update) : 차변 · 대변만, 갱신 키는 추정 (saveMok 주석)
 *   · d_geolsan004_04 (항별 tb_ab014) 는 원본 화면에서 쓰지 않아 넣지 않음. 목별 인쇄 양식(_07_prt)은 원본에 없음
 *  ※ 원본 버그 (그대로 옮김) ──────────────────────────────────────────────────────────
 *   [1] (버그 아님, 2026-12-17 확인) 체크박스 칸 : 계좌별잔액 = echk04 (tb_ab015), 카드별잔액 = echk03 (tb_ab016).
 *       화면 순서(계좌 → 카드)와 칸 번호가 반대일 뿐 스크립트와 맞다
 *   [2] 목별(tb_ab017) 은 기준년도 전표(tb_aa010) 만 합친다 — 앞 해의 목별 기초(tb_ab017 이월분)를 더하지 않아 누적되지 않음
 *   [3] 앞 연도 이월 누락 검사 : 「전기잔액 입력년도」를 tb_ab002 의 yymm(연도00, 6자리) 로 읽고 + 1 해서 연도처럼 쓴다
 *       → '01' 기초가 있으면 202301 부터 세어 반복문이 돌지 않는다 (검사 무력). 없으면 2011 부터 검사
 *   [4] 이월취소의 뒤 연도 검사는 자료가 아니라 「오늘」 기준 작년부터 센다
 *   [5] 이월취소는 직접 입력한 기초잔액('01') 과, 이월생성이 만들지 않는 부서(tb_ab011) · 항(tb_ab014) 도 지운다.
 *       고유목적 · 수익사업 나눔(tb_ab002busi) 은 지우지 않아 다시 이월하면 예전 나눔이 남는다
 *   [6] 저장 : 4칸 모두 0 인 줄은 건너뛰어 예전 나눔이 그대로 남는다 · 합계 검사가 차변 · 대변을 구분하지 않는다
 *   [7] 월마감 화면은 이월 자료가 있으면 한 달 해제를 막고, 이월취소는 12달 모두 해제를 요구한다
 *       → 해제는 월마감 [일괄처리] N (이월 검사 없음) 으로만 된다
 *  ────────────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Service
public class CarryOverService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}

	/** custcd · spjangcd + wf_key 값 */
	private MapSqlParameterSource key(String fyy) {
		if (fyy == null || fyy.isBlank()) throw new IllegalArgumentException("이월년도를 입력하세요");
		fyy = fyy.trim();
		if (!fyy.matches("\\d{4}")) throw new IllegalArgumentException("이월년도를 정확히 입력하세요");
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRows("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd)).stream().findFirst().orElse(null);
		String y1 = String.format("%04d", Integer.parseInt(fyy) + 1);
		return new MapSqlParameterSource().addValue("custcd", b == null ? "" : s(b.get("custcd"))).addValue("spjangcd", spjangcd)
			.addValue("yyyy", fyy).addValue("yyyy1", y1).addValue("yyyymm1", y1 + "00").addValue("yymmdd1", y1 + "0000");
	}
	private long cnt(String sql, MapSqlParameterSource p) {
		Map<String, Object> r = sqlRunner.getRows(sql, p).stream().findFirst().orElse(null);
		return r == null ? 0 : n(r.get("cnt"));
	}
	/** gf_chk_end1 : 그 달이 마감(Y) 이면 true */
	private boolean closed(MapSqlParameterSource p, String yyyymm) {
		return cnt("SELECT COUNT(*) AS cnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :ym AND endyn = 'Y'",
			p.addValue("ym", yyyymm)) > 0;
	}

	// ───────────────────────────── 조회 ─────────────────────────────

	public List<Map<String, Object>> list(String fyy, String flag) {
		MapSqlParameterSource p = key(fyy);
		String sql = switch (s(flag)) {
			case "2" -> SQL_LIST_CLT;
			case "3" -> SQL_LIST_BUD;
			case "4" -> SQL_LIST_BANK;
			case "5" -> SQL_LIST_CARD;
			case "6" -> SQL_LIST_MOK;
			default -> SQL_LIST_ACC;
		};
		List<Map<String, Object>> rows = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows(sql, p)) rows.add(new LinkedHashMap<>(r));
		if ("1".equals(s(flag)) || s(flag).isEmpty()) {
			// 원본 dw_1 RetrieveEnd : tb_ab002busi 의 고유목적(1) · 수익사업(2) 나눔 (웹은 한 번에 읽는다 · 업체 조건 추가)
			Map<String, Map<String, Object>> busi = new HashMap<>();
			for (Map<String, Object> b : sqlRunner.getRows("""
				SELECT acccd, busipur, dramt, cramt FROM tb_ab002busi
				 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :yyyymm1 AND busipur IN ('1', '2')
				""", p)) busi.put(s(b.get("acccd")) + "|" + s(b.get("busipur")), b);
			for (Map<String, Object> r : rows) {
				Map<String, Object> a = busi.get(s(r.get("acccd")) + "|1"), c = busi.get(s(r.get("acccd")) + "|2");
				r.put("budramta", a == null ? 0L : n(a.get("dramt"))); r.put("bucramta", a == null ? 0L : n(a.get("cramt")));
				r.put("budramtb", c == null ? 0L : n(c.get("dramt"))); r.put("bucramtb", c == null ? 0L : n(c.get("cramt")));
			}
		}
		return rows;
	}

	// ───────────────────────────── 이월생성 (pb_1) ─────────────────────────────

	@Transactional
	public Map<String, Object> create(Map<String, Object> body) {
		MapSqlParameterSource p = key(s(body.get("fyy")));
		String yyyy = (String) p.getValue("yyyy");
		boolean e1 = "1".equals(s(body.get("echk01"))), e2 = "1".equals(s(body.get("echk02"))),
			e3 = "1".equals(s(body.get("echk03"))), e4 = "1".equals(s(body.get("echk04"))), e5 = "1".equals(s(body.get("echk05")));

		for (int m = 1; m <= 12; m++)
			if (!closed(p, yyyy + String.format("%02d", m)))
				throw new IllegalStateException("해당년도 " + String.format("%02d", m) + "월이 마감되어야 이월작업을 수행할 수 있습니다.");

		// 앞 연도 이월 누락 검사 (버그 [3] 그대로)
		String chk = String.valueOf(Integer.parseInt(yyyy) - 1);
		Map<String, Object> fr = sqlRunner.getRows("""
			SELECT TOP 1 yymm FROM tb_ab002 WHERE custcd = :custcd AND spjangcd = :spjangcd AND iweol_gubun = '01' AND SUBSTRING(yymm, 5, 2) = '00' ORDER BY yymm DESC
			""", p).stream().findFirst().orElse(null);
		String fir = fr == null || s(fr.get("yymm")).isEmpty() ? "2010" : s(fr.get("yymm"));
		long firstYear = Long.parseLong(fir) + 1;
		for (long h = firstYear; h <= Long.parseLong(chk); h++) {
			String y = String.valueOf(h);
			if (cnt("SELECT COUNT(*) AS cnt FROM tb_aa009 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LEFT(spdate, 4) = :y", p.addValue("y", y)) == 0) continue;
			String ny = String.valueOf(h + 1);
			if (cnt("SELECT COUNT(*) AS cnt FROM tb_ab002 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LEFT(yymm, 4) = :y AND iweol_gubun = '02'", p.addValue("y", ny)) == 0)
				throw new IllegalStateException("해당년도: (" + ny + "년) 가  마감되어야 이월작업을 수행할 수 있습니다.");
		}
		if (afterIweol(p)) throw new IllegalStateException("이미 이월되었거나 이월될년도에 잔액을 등록하였습니다.");
		if (!hasBase(p)) throw new IllegalStateException("이월할 자료가 존재하지 않습니다.");

		List<String> done = new ArrayList<>();
		if (e1) { sqlRunner.execute(INS_AB001, p); sqlRunner.execute(INS_AB002, p); done.add("계정"); }
		if (e2) { sqlRunner.execute(INS_AB010, p); done.add("거래처"); }
		if (e4) { sqlRunner.execute(INS_AB015, p); done.add("계좌"); }      // echk04 = 계좌별잔액
		if (e3) { sqlRunner.execute(INS_AB016, p); done.add("카드"); }      // echk03 = 카드별잔액
		if (e5) { sqlRunner.execute(INS_AB017, p); done.add("목별"); }
		Map<String, Object> out = new HashMap<>();
		out.put("year", p.getValue("yyyy1"));
		out.put("done", done);
		return out;
	}

	/** wf_chk_after_iweol('iweol') : 다음 해 기초에 금액 있는 자료가 있으면 true */
	/** 결산 대시보드용 : fyy 년도 자료가 다음 해로 이월됐는지 (조회만, 원본에 없는 기능) */
	public Map<String, Object> status(String fyy) {
		MapSqlParameterSource p = key(fyy);
		Map<String, Object> out = new HashMap<>();
		out.put("year", p.getValue("yyyy"));
		out.put("nextYear", p.getValue("yyyy1"));
		out.put("carried", afterIweol(p));
		out.put("hasBase", hasBase(p));
		return out;
	}

	private boolean afterIweol(MapSqlParameterSource p) {
		String w = " a, tb_ac001 b WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND ISNULL(a.dramt, 0) + ISNULL(a.cramt, 0) <> 0";
		if (cnt("SELECT COUNT(a.acccd) AS cnt FROM tb_ab001" + w + " AND a.yymmdd = :yymmdd1", p) > 0) return true;
		for (String t : new String[]{"tb_ab002", "tb_ab010", "tb_ab011", "tb_ab014", "tb_ab015", "tb_ab016"})
			if (cnt("SELECT COUNT(a.acccd) AS cnt FROM " + t + w + " AND a.yymm = :yyyymm1", p) > 0) return true;
		return false;
	}
	/** wf_chk_iweol : 기준년도 집계 자료가 있으면 true */
	private boolean hasBase(MapSqlParameterSource p) {
		String w = " a, tb_ac001 b WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd";
		if (cnt("SELECT COUNT(a.acccd) AS cnt FROM tb_ab001" + w + " AND SUBSTRING(a.yymmdd, 1, 4) = :yyyy", p) > 0) return true;
		for (String t : new String[]{"tb_ab002", "tb_ab010", "tb_ab011", "tb_ab014", "tb_ab015", "tb_ab016"})
			if (cnt("SELECT COUNT(a.acccd) AS cnt FROM " + t + w + " AND SUBSTRING(a.yymm, 1, 4) = :yyyy", p) > 0) return true;
		return false;
	}

	// ───────────────────────────── 이월취소 (pb_2) ─────────────────────────────

	@Transactional
	public Map<String, Object> cancel(Map<String, Object> body) {
		String fyy = s(body.get("fyy"));
		MapSqlParameterSource p = key(fyy);
		String yyyy = (String) p.getValue("yyyy");
		for (int m = 1; m <= 12; m++)
			if (closed(p, yyyy + String.format("%02d", m)))
				throw new IllegalStateException("해당년도 " + String.format("%02d", m) + "월 마감취소 후 이월작업을 수행할 수 있습니다.");

		int last = LocalDate.now().getYear() - 1;   // 버그 [4]
		if (!String.valueOf(last).equals(fyy)) {
			for (int h = last; h >= Integer.parseInt(fyy) + 1; h--) {
				if (cnt("SELECT COUNT(*) AS cnt FROM tb_aa009 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LEFT(spdate, 4) = :y", p.addValue("y", String.valueOf(h))) == 0) continue;
				if (cnt("SELECT COUNT(*) AS cnt FROM tb_ab002 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LEFT(yymm, 4) = :y AND iweol_gubun = '02'", p.addValue("y", String.valueOf(h + 1))) > 0)
					throw new IllegalStateException("해당년도: (" + h + "년) 가  마감취소 후  이월취소 작업을 수행할 수 있습니다.");
			}
		}
		// wf_delete_iweol (버그 [5] 그대로 — 사용자 결정)
		int k = sqlRunner.execute("DELETE FROM tb_ab001 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymmdd = :yymmdd1", p);
		for (String t : new String[]{"tb_ab002", "tb_ab010", "tb_ab011", "tb_ab014", "tb_ab015", "tb_ab016", "tb_ab017"})
			k += sqlRunner.execute("DELETE FROM " + t + " WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :yyyymm1", p);
		Map<String, Object> out = new HashMap<>();
		out.put("year", p.getValue("yyyy1"));
		out.put("deleted", k);
		return out;
	}

	// ───────────────────────────── 저장 (pb_3, 조회조건 1) ─────────────────────────────

	@Transactional
	@SuppressWarnings("unchecked")
	public void saveBusi(Map<String, Object> body) {
		MapSqlParameterSource p = key(s(body.get("fyy")));
		List<Map<String, Object>> rows = (List<Map<String, Object>>) body.getOrDefault("rows", List.of());
		if (rows.isEmpty()) return;
		// 상위 합계('02') 지우고 다시 쌓는다 (원본은 업체 · 사업장 조건 없음)
		sqlRunner.execute("DELETE FROM tb_ab002busi WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :yyyymm1 AND iweol_gubun = '02'", p);
		for (Map<String, Object> r : rows) {
			String acccd = s(r.get("acccd"));
			long dr = n(r.get("dramt")), cr = n(r.get("cramt"));
			long ad = n(r.get("budramta")), ac = n(r.get("bucramta")), bd = n(r.get("budramtb")), bc = n(r.get("bucramtb"));
			long sum = ad + ac + bd + bc;
			if (sum == 0) continue;                                  // 버그 [6]
			if (dr == 0 && cr == 0) throw new IllegalStateException("잔액을 확인하세요. (계정 " + acccd + ")");
			if (sum != dr + cr) throw new IllegalStateException("잔액이 일치하지 않습니다. (계정 " + acccd + ")");
			p.addValue("acccd", acccd).addValue("accnm", s(r.get("accnm")))
				.addValue("ad", ad).addValue("ac", ac).addValue("bd", bd).addValue("bc", bc);
			boolean has = cnt("SELECT COUNT(*) AS cnt FROM tb_ab002busi WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :yyyymm1 AND acccd = :acccd", p) > 0;
			if (!has) {
				sqlRunner.execute("""
					INSERT INTO tb_ab002busi (custcd, spjangcd, yymm, acccd, accnm, busipur, dramt, cramt, iweol_gubun)
					VALUES (:custcd, :spjangcd, :yyyymm1, :acccd, :accnm, '1', :ad, :ac, '01')""", p);
				sqlRunner.execute("""
					INSERT INTO tb_ab002busi (custcd, spjangcd, yymm, acccd, accnm, busipur, dramt, cramt, iweol_gubun)
					VALUES (:custcd, :spjangcd, :yyyymm1, :acccd, :accnm, '2', :bd, :bc, '01')""", p);
			} else {
				sqlRunner.execute("UPDATE tb_ab002busi SET dramt = :ad, cramt = :ac WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = :acccd AND busipur = '1' AND yymm = :yyyymm1", p);
				sqlRunner.execute("UPDATE tb_ab002busi SET dramt = :bd, cramt = :bc WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = :acccd AND busipur = '2' AND yymm = :yyyymm1", p);
			}
			levelup(p, acccd, ad, ac, bd, bc);
		}
	}

	/**
	 * pb_3 조회조건 6 (목별) : 원본 dw_1.Update() — 고친 줄의 차변 · 대변을 tb_ab017 에 저장.
	 * 고칠 수 있는 칸과 갱신 키는 _07 DW 의 Update 속성을 받기 전이라 차변 · 대변, 키 = 업체 · 사업장 · 년월 · 계정 · 항 · 목 · 세입세출 (추정)
	 */
	@Transactional
	@SuppressWarnings("unchecked")
	public int saveMok(Map<String, Object> body) {
		MapSqlParameterSource p = key(s(body.get("fyy")));
		int k = 0;
		for (Map<String, Object> r : (List<Map<String, Object>>) body.getOrDefault("rows", List.of())) {
			p.addValue("ym", s(r.get("yymm"))).addValue("acccd", s(r.get("acccd"))).addValue("it1cd", s(r.get("it1cd")))
				.addValue("it2cd", s(r.get("it2cd"))).addValue("tiosec", s(r.get("tiosec")))
				.addValue("dr", n(r.get("dramt"))).addValue("cr", n(r.get("cramt")));
			int u = sqlRunner.execute("""
				UPDATE tb_ab017 SET dramt = :dr, cramt = :cr
				 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :ym AND acccd = :acccd
				   AND it1cd = :it1cd AND it2cd = :it2cd AND ISNULL(tiosec, '') = :tiosec AND iweol_gubun = '02'
				""", p);
			if (u == 0) throw new IllegalStateException("저장할 줄을 찾지 못했습니다. 다시 조회하세요. (계정 " + s(r.get("acccd")) + ")");
			k += u;
		}
		return k;
	}

	/** wf_levelup : 상위 계정 고유목적 · 수익사업 합계 ('02') */
	private void levelup(MapSqlParameterSource p, String acccd, long ad, long ac, long bd, long bc) {
		Map<String, Object> a = acc(p, acccd);
		int lv = a == null ? 0 : (int) n(a.get("acclv"));
		String u = a == null ? "" : s(a.get("uacccd"));
		while (lv > 0 && !u.isEmpty()) {
			p.addValue("u", u);
			boolean has = cnt("SELECT COUNT(*) AS cnt FROM tb_ab002busi WHERE custcd = :custcd AND spjangcd = :spjangcd AND yymm = :yyyymm1 AND acccd = :u", p) > 0;
			if (!has) {
				Map<String, Object> ua = acc(p, u);
				p.addValue("unm", ua == null ? "" : s(ua.get("accnm"))).addValue("ad", ad).addValue("ac", ac).addValue("bd", bd).addValue("bc", bc);
				sqlRunner.execute("""
					INSERT INTO tb_ab002busi (custcd, spjangcd, yymm, acccd, accnm, busipur, dramt, cramt, iweol_gubun)
					VALUES (:custcd, :spjangcd, :yyyymm1, :u, :unm, '1', :ad, :ac, '02')""", p);
				sqlRunner.execute("""
					INSERT INTO tb_ab002busi (custcd, spjangcd, yymm, acccd, accnm, busipur, dramt, cramt, iweol_gubun)
					VALUES (:custcd, :spjangcd, :yyyymm1, :u, :unm, '2', :bd, :bc, '02')""", p);
			} else {
				sqlRunner.execute("""
					UPDATE tb_ab002busi SET dramt = ISNULL(dramt, 0) + :ad, cramt = ISNULL(cramt, 0) + :ac
					 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = :u AND busipur = '1' AND yymm = :yyyymm1""",
					p.addValue("ad", ad).addValue("ac", ac));
				sqlRunner.execute("""
					UPDATE tb_ab002busi SET dramt = ISNULL(dramt, 0) + :bd, cramt = ISNULL(cramt, 0) + :bc
					 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = :u AND busipur = '2' AND yymm = :yyyymm1""",
					p.addValue("bd", bd).addValue("bc", bc));
			}
			Map<String, Object> ua = acc(p, u);
			lv = ua == null ? 0 : (int) n(ua.get("acclv"));
			u = ua == null ? "" : s(ua.get("uacccd"));
		}
	}
	private Map<String, Object> acc(MapSqlParameterSource p, String acccd) {
		return sqlRunner.getRows("SELECT acclv, uacccd, accnm FROM tb_ac001 WHERE custcd = :custcd AND acccd = :x",
			new MapSqlParameterSource().addValue("custcd", p.getValue("custcd")).addValue("x", acccd)).stream().findFirst().orElse(null);
	}

	// ───────────────────────────── SQL ─────────────────────────────

	/** d_geolsan004_01 */
	private static final String SQL_LIST_ACC = """
		SELECT a.yymm, a.acccd, a.accnm, a.dramt, a.cramt, b.drcr
		  FROM tb_ab002 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd
		""";
	/** d_geolsan004_02 (거래처) */
	private static final String SQL_LIST_CLT = """
		SELECT a.yymm, a.acccd, a.accnm, a.cltcd AS cd, a.cltnm AS nm, a.dramt, a.cramt
		  FROM tb_ab010 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd, a.cltcd
		""";
	/** d_geolsan004_03 (부서) — 이월생성이 부서를 만들지 않아(주석) 보통 빈 목록 */
	private static final String SQL_LIST_BUD = """
		SELECT a.yymm, a.acccd, a.accnm, a.budcd AS cd, a.budnm AS nm, a.dramt, a.cramt
		  FROM tb_ab011 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd, a.budcd
		""";
	/** d_geolsan004_05 (계좌) */
	private static final String SQL_LIST_BANK = """
		SELECT a.yymm, a.acccd, a.accnm, a.bankcd AS cd, a.banknm AS nm, a.dramt, a.cramt
		  FROM tb_ab015 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd, a.bankcd
		""";
	/** d_geolsan004_06 (카드) */
	private static final String SQL_LIST_CARD = """
		SELECT a.yymm, a.acccd, a.accnm, a.cardnum AS cd, a.cardnm AS nm, a.dramt, a.cramt
		  FROM tb_ab016 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd, a.cardnum
		""";
	/** d_geolsan004_07 (목별) — 항명은 TB_X0003 ('00' + it1cd = a.it1cd) · 고칠 수 있는 목록 (dw_1.Update) */
	private static final String SQL_LIST_MOK = """
		SELECT a.yymm, a.acccd, a.accnm, a.it1cd, a.it2cd, a.tiosec,
		       (SELECT it1nm FROM TB_X0003 WHERE '00' + it1cd = a.it1cd AND tiosec = a.tiosec) AS cd, a.it2nm AS nm, a.dramt, a.cramt
		  FROM tb_ab017 a, tb_ac001 b
		 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND b.spyn = '1' AND b.useyn = '1' AND a.iweol_gubun = '02'
		   AND a.custcd = :custcd AND a.spjangcd = :spjangcd AND a.yymm = :yyyymm1
		 ORDER BY a.acccd, a.it2nm
		""";

	/** 원본 pb_1 : 계정별 일집계 이월 */
	private static final String INS_AB001 = """
		INSERT INTO tb_ab001
		SELECT z.custcd, z.spjangcd, z.yymmdd, z.acccd, z.accnm,
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.iweol_gubun, '0'
		  FROM (SELECT i.custcd, i.spjangcd, i.yymmdd, i.acccd, i.accnm, SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt, MIN(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, :yymmdd1 AS yymmdd, a.acccd, SUBSTRING(b.accnm, 1, 30) + '(이월금액)' AS accnm,
		                       ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, '02' AS iw_gubun
		                  FROM tb_ab001 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.yymmdd, 1, 4) = :yyyy AND a.acccd >= '0001' AND a.acccd <= '3999') i
		         GROUP BY i.custcd, i.spjangcd, i.yymmdd, i.acccd, i.accnm) z
		""";
	/** 원본 pb_1 : 계정별 월집계 이월 */
	private static final String INS_AB002 = """
		INSERT INTO tb_ab002
		SELECT z.custcd, z.spjangcd, LEFT(z.yymm, 6), z.acccd, LEFT(z.accnm, 40),
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.iweol_gubun, '0'
		  FROM (SELECT i.custcd, i.spjangcd, i.yymm, i.acccd, i.accnm, SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt, MIN(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, :yymmdd1 AS yymm, a.acccd, SUBSTRING(b.accnm, 1, 30) + '(이월금액)' AS accnm,
		                       ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, '02' AS iw_gubun
		                  FROM tb_ab002 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.yymm, 1, 4) = :yyyy AND a.acccd >= '0001' AND a.acccd <= '3999') i
		         GROUP BY i.custcd, i.spjangcd, i.yymm, i.acccd, i.accnm) z
		""";
	/** 원본 pb_1 : 거래처 계정별 이월 */
	private static final String INS_AB010 = """
		INSERT INTO tb_ab010
		SELECT z.custcd, z.spjangcd, LEFT(z.yymm, 6), z.acccd, z.cltcd, CAST(z.accnm AS VARCHAR(40)), z.cltnm,
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.gubun, z.iweol_gubun, '0'
		  FROM (SELECT i.custcd, i.spjangcd, i.yymm, i.acccd, i.cltcd, i.accnm, MIN(i.cltnm) AS cltnm, SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt,
		               MIN(i.gubun) AS gubun, MIN(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, :yymmdd1 AS yymm, a.acccd, a.cltcd, a.cltnm, SUBSTRING(b.accnm, 1, 30) + '(이월금액)' AS accnm,
		                       ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, a.gubun, '02' AS iw_gubun
		                  FROM tb_ab010 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.yymm, 1, 4) = :yyyy AND LEN(a.cltcd) > 0 AND a.cltcd <> '99999'
		                   AND a.acccd >= '0001' AND a.acccd <= '3999') i
		         GROUP BY i.custcd, i.spjangcd, i.acccd, i.cltcd, i.yymm, i.accnm) z
		""";
	/** 원본 pb_1 : 계좌 계정별 이월 */
	private static final String INS_AB015 = """
		INSERT INTO tb_ab015
		SELECT z.custcd, z.spjangcd, LEFT(z.yymm, 6), z.acccd, z.bankcd, z.accnum, z.banknm, CAST(z.accnm AS VARCHAR(40)),
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.iweol_gubun, '0'
		  FROM (SELECT i.custcd, i.spjangcd, i.yymm, i.acccd, i.bankcd, i.accnm, SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt,
		               MAX(i.banknm) AS banknm, MAX(i.accnum) AS accnum, MAX(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, :yymmdd1 AS yymm, a.acccd, a.bankcd, a.banknm, a.accnum,
		                       SUBSTRING(b.accnm, 1, 30) + '(이월금액)' AS accnm, ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, '02' AS iw_gubun
		                  FROM tb_ab015 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.yymm, 1, 4) = :yyyy AND a.acccd >= '0001' AND a.acccd <= '3999') i
		         GROUP BY i.custcd, i.spjangcd, i.acccd, i.bankcd, i.yymm, i.accnm) z
		""";
	/** 원본 pb_1 : 카드 계정별 이월 */
	private static final String INS_AB016 = """
		INSERT INTO tb_ab016
		SELECT z.custcd, z.spjangcd, LEFT(z.yymm, 6), z.acccd, z.cardnum, z.accnm, z.cardnm,
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.iweol_gubun, '0'
		  FROM (SELECT i.custcd, i.spjangcd, i.yymm, i.acccd, i.cardnum, i.accnm, SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt,
		               MAX(ISNULL(i.cardnm, '')) AS cardnm, MAX(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, LEFT(:yymmdd1, 6) AS yymm, a.acccd, a.cardnum, a.cardnm,
		                       SUBSTRING(b.accnm, 1, 10) + '(이월금액)' AS accnm, ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, '02' AS iw_gubun
		                  FROM tb_ab016 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.yymm, 1, 4) = :yyyy AND a.acccd >= '0001' AND a.acccd <= '3999'
		                   AND (a.cardnum IS NOT NULL AND LEN(a.cardnum) > 0)) i
		         GROUP BY i.custcd, i.spjangcd, i.acccd, i.cardnum, i.yymm, i.accnm) z
		""";
	/** 원본 pb_1 : 목별 집계 이월 (전표 tb_aa010 에서 — 버그 [2]) */
	private static final String INS_AB017 = """
		INSERT INTO tb_ab017
		SELECT z.custcd, z.spjangcd, LEFT(z.yymmdd, 6), z.acccd, z.it1cd, z.it2cd, z.accnm,
		       CASE WHEN z.dramt - z.cramt > 0 THEN z.dramt - z.cramt ELSE 0 END,
		       CASE WHEN z.cramt - z.dramt > 0 THEN z.cramt - z.dramt ELSE 0 END,
		       z.it2nm, '0', z.iweol_gubun, z.tiosec
		  FROM (SELECT i.custcd, i.spjangcd, i.yymmdd, i.acccd, i.it1cd, i.it2cd, i.it2nm, i.tiosec, i.accnm,
		               SUM(i.dramt) AS dramt, SUM(i.cramt) AS cramt, MIN(i.iw_gubun) AS iweol_gubun
		          FROM (SELECT a.custcd, a.spjangcd, :yymmdd1 AS yymmdd, a.acccd, a.it1cd, a.it2cd,
		                       (SELECT it2nm FROM TB_X0004 WHERE it2cd = a.it2cd AND tiosec = a.tiosec) + '(이월금액)' AS it2nm,
		                       a.tiosec, SUBSTRING(b.accnm, 1, 30) AS accnm, ISNULL(a.dramt, 0) AS dramt, ISNULL(a.cramt, 0) AS cramt, '02' AS iw_gubun
		                  FROM tb_aa010 a, tb_ac001 b
		                 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		                   AND SUBSTRING(a.spdate, 1, 4) = :yyyy AND a.acccd >= '0001' AND a.acccd <= '3999') i
		         GROUP BY i.custcd, i.spjangcd, i.acccd, i.it1cd, i.it2cd, i.it2nm, i.tiosec, i.yymmdd, i.accnm) z
		""";
}
