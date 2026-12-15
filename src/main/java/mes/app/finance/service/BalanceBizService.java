package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.text.DecimalFormat;
import java.util.*;

/**
 * 사업구분별재무상태표 (원본 w_book28 / d_book28)
 *
 *  wf_balance(flag) : flag 별 DW 를 dw_tmp 로 조회 → dw_tmp RetrieveEnd(0 처리 · 차감계정 · 상위합계) → 3998/3999 추가 · 총계
 *     '1' 통합 d_book20 / '2' 공익목적 d_book20_busi01 (busipur = 1) / '3' 기타(수익+공통) d_book20_busi02 (busipur <> 1)
 *  ue_retrieve      : 계정 틀(d_book28)에
 *     '1' → 통합 칸(tot) · 당기순이익 = 자산총계 − 부채와자본총계 → 3810 · 3998 · 3999 · 3810 상위 · [당기순이익] 줄
 *     '2' → 공익 칸(n/bdramt) · 3810 과 그 상위 · 3998 · 3999 에 당기순이익
 *     '3' → 기타 칸(n/bcramt)
 *     마지막에 통합 = 공익 + 기타 로 다시 계산하고 0 인 줄 삭제
 *  계정 금액 : 차감 전 금액(ndramt)이 있으면 그것, 없으면 잔액. 차감계정이 있는 계정은 음수로.
 */
@Slf4j
@Service
public class BalanceBizService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static Long num(Object o) {
		if (o == null) return null;
		if (o instanceof Number) return ((Number) o).longValue();
		String t = String.valueOf(o).trim();
		if (t.isEmpty()) return null;
		try { return new java.math.BigDecimal(t).longValue(); } catch (Exception e) { return null; }
	}
	private static long z(Long v) { return v == null ? 0L : v; }

	/** dw_tmp 한 줄 */
	static class T {
		String acccd, drcr, spyn, cacccd, formnm, uacccd;
		Integer acclv;
		Long ndramt, ncramt, bdramt, bcramt;
	}

	/** 화면(dw_1) 한 줄 */
	static class R {
		String acccd, spyn, formnm, uacccd, kind = "";
		Integer acclv;
		long totn, totb, pubn, pubb, etcn, etcb;

		Map<String, Object> toMap() {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("acccd", acccd); m.put("acclv", acclv); m.put("formnm", formnm == null ? "" : formnm); m.put("kind", kind);
			boolean txt = "inc".equals(kind);
			m.put("totnamt", txt ? null : totn); m.put("ndramt", txt ? null : pubn); m.put("ncramt", txt ? null : etcn);
			m.put("totbamt", txt ? null : totb); m.put("bdramt", txt ? null : pubb); m.put("bcramt", txt ? null : etcb);
			return m;
		}
	}

	private static <X> int find(List<X> rows, java.util.function.Function<X, String> key, String acccd) {
		if (acccd == null || acccd.isEmpty()) return -1;
		for (int i = 0; i < rows.size(); i++) if (acccd.equals(key.apply(rows.get(i)))) return i;
		return -1;
	}
	private static int ft(List<T> rows, String cd) { return find(rows, t -> t.acccd, cd); }
	private static int fr(List<R> rows, String cd) { return find(rows, r -> r.acccd, cd); }

	public Map<String, Object> read(String ntodateIn, String btodateIn) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRow("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd));
		String custcd = b == null ? "" : s(b.get("custcd"));
		String ntodate = digits(ntodateIn), btodate = digits(btodateIn);
		if (ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (btodate.length() != 8) throw new IllegalArgumentException("전기일자를 입력하세요.");

		String nfrdate = ntodate.substring(0, 4) + "0000";
		String bfrdate = btodate.substring(0, 4) + "0000";
		Map<String, Object> basic = sqlRunner.getRow("""
			SELECT TOP 1 yymm FROM tb_ab002
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND SUBSTRING(yymm, 5, 2) = '00' AND iweol_gubun = '01'
			""", new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd));
		String by = basic == null ? "" : s(basic.get("yymm"));
		if (by.length() >= 4 && by.substring(0, 4).equals(nfrdate.substring(0, 4))) bfrdate = nfrdate;

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", nfrdate).addValue("ntodate", ntodate)
			.addValue("bfrdate", bfrdate).addValue("btodate", btodate);

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("ntodate", ntodate);
		out.put("btodate", btodate);
		out.put("nterm", term(custcd, ntodate));
		out.put("bterm", term(custcd, btodate));

		// ── 계정 틀 (d_book28 : 재무상태표 계정, 금액 0) + 3998 · 3999 ──
		List<R> rows = new ArrayList<>();
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd, acclv, spyn, formnm, uacccd FROM TB_AC001
			 WHERE custcd = :custcd AND dcpl = '1' ORDER BY acccd
			""", p)) rows.add(newR(a));
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd, acclv, spyn, formnm, uacccd FROM TB_AC001
			 WHERE custcd = :custcd AND acccd IN ('3998', '3999') AND useyn = '1' ORDER BY acccd
			""", p)) if (fr(rows, s(a.get("acccd"))) < 0) rows.add(newR(a));
		rows.sort(Comparator.comparing(r -> r.acccd == null ? "" : r.acccd));
		if (rows.isEmpty()) { out.put("rows", List.of()); return out; }

		// ══ 1) 통합 ══
		List<T> t1 = balance(p, SQL_TOTAL);
		setTotals(rows, t1, 'T');
		copyAccounts(rows, t1, 'T', 0, 0);

		// 당기순이익 = 자산총계 − 부채와자본총계 (통합 칸 기준)
		int f3810 = fr(rows, "3810"), f3998 = fr(rows, "3998"), f3999 = fr(rows, "3999"), f1999 = fr(rows, "1999");
		long a4 = f3810 >= 0 ? rows.get(f3810).totn : 0, p4 = f3810 >= 0 ? rows.get(f3810).totb : 0;
		long a5 = f3998 >= 0 ? rows.get(f3998).totn : 0, p5 = f3998 >= 0 ? rows.get(f3998).totb : 0;
		long a6 = f3999 >= 0 ? rows.get(f3999).totn : 0, p6 = f3999 >= 0 ? rows.get(f3999).totb : 0;
		long a10 = f1999 >= 0 ? rows.get(f1999).totn : 0, p10 = f1999 >= 0 ? rows.get(f1999).totb : 0;
		long inc = a10 - a6, pinc = p10 - p6;
		if (f3810 >= 0) { rows.get(f3810).totn = a4 + inc; rows.get(f3810).totb = p4 + pinc; }
		if (f3998 >= 0) { rows.get(f3998).totn = a5 + inc; rows.get(f3998).totb = p5 + pinc; }
		if (f3999 >= 0) { rows.get(f3999).totn = a6 + inc; rows.get(f3999).totb = p6 + pinc; }
		upChain(rows, f3810 >= 0 ? rows.get(f3810).uacccd : "", inc, pinc, 'T');

		int f1 = f3810 >= 0 ? f3810 : fr(rows, "3800");
		for (int i = f1 + 1; i < rows.size(); i++) {
			String cd = rows.get(i).acccd;
			if (cd != null && cd.startsWith("38")) { f1 = i; break; }
		}
		if (inc == 0) inc = ab3810(custcd, spjangcd, ntodate);
		if (pinc == 0) pinc = ab3810(custcd, spjangcd, btodate);
		int fk = fr(rows, "9500");
		if (fk >= 0 && "S_KBC".equals(custcd)) {   // 볼링 요청
			inc += rows.get(fk).totn;
			rows.remove(fk);
			if (fk < f1) f1--;
		}
		DecimalFormat df = new DecimalFormat("#,##0");
		List<R> add = new ArrayList<>();
		add.add(textRow("    " + (inc < 0 ? "[ 당   기   순  손  실 ]" : "[ 당   기   순  이  익 ]")));
		if ("1".equals(balflag(custcd, spjangcd))) add.add(textRow("    당기: "));
		else { add.add(textRow("    당기 (" + df.format(inc) + ")")); add.add(textRow("    전기 (" + df.format(pinc) + ")")); }
		rows.addAll(Math.max(0, f1 + 1), add);

		// ══ 2) 공익목적사업 ══
		List<T> t2 = balance(p, SQL_BUSI.replace("{BUSI}", "= '1'"));
		setTotals(rows, t2, 'P');
		copyAccounts(rows, t2, 'P', inc, pinc);    // 3810 에 당기순이익
		f3810 = fr(rows, "3810");
		upChain(rows, f3810 >= 0 ? rows.get(f3810).uacccd : "", inc, pinc, 'P');
		f3998 = fr(rows, "3998"); f3999 = fr(rows, "3999");
		if (f3998 >= 0) { rows.get(f3998).pubn += inc; rows.get(f3998).pubb += pinc; }
		if (f3999 >= 0) { rows.get(f3999).pubn += inc; rows.get(f3999).pubb += pinc; }

		// ══ 3) 기타사업 (수익 + 공통) ══
		List<T> t3 = balance(p, SQL_BUSI.replace("{BUSI}", "<> '1'"));
		setTotals(rows, t3, 'E');
		copyAccounts(rows, t3, 'E', 0, 0);

		// ══ 마무리 : 통합 = 공익 + 기타, 0 줄 삭제 ══
		for (int i = rows.size() - 1; i >= 0; i--) {
			R r = rows.get(i);
			String cd = r.acccd == null ? "" : r.acccd;
			if (cd.isEmpty()) continue;
			boolean allZero = r.totn == 0 && r.totb == 0 && r.pubn == 0 && r.pubb == 0 && r.etcn == 0 && r.etcb == 0;   // 통합은 고치기 전 값
			r.totn = r.pubn + r.etcn;
			r.totb = r.pubb + r.etcb;
			if (("3998".equals(cd) || "3999".equals(cd)) && allZero) { rows.remove(i); continue; }
			Integer lv = r.acclv;
			if (lv != null && (lv == 0 || lv == 1 || lv == 2) && cd.startsWith("1")) continue;
			if (lv != null && (lv == 0 || lv == 1) && (cd.startsWith("2") || cd.startsWith("3"))) continue;
			if (Set.of("3998", "3999", "3200", "3400", "3600", "3810", "3800").contains(cd)) continue;
			if (allZero) rows.remove(i);
		}

		List<Map<String, Object>> list = new ArrayList<>();
		rows.forEach(r -> list.add(r.toMap()));
		out.put("rows", list);
		return out;
	}


	/**
	 * 회계 기수 (원본 gf_get_term) : TB_AC020 에서 그 날짜가 든 기간의 term.
	 *  원본은 업체 조건 없이 읽어서, 화면을 열 때 다른 업체 기수 자료를 지웠다 (DELETE tb_ac020 WHERE custcd <> 내 업체).
	 *  웹은 지우지 않고 업체 조건으로 읽는다.
	 */
	private String term(String custcd, String ymd) {
		try {
			Map<String, Object> r = sqlRunner.getRow(
				"SELECT TOP 1 term FROM TB_AC020 WHERE custcd = :c AND :d BETWEEN frdate AND todate ORDER BY frdate DESC",
				new MapSqlParameterSource().addValue("c", custcd).addValue("d", ymd));
			return r == null || r.get("term") == null ? "" : String.valueOf(r.get("term")).trim();
		} catch (Exception e) { return ""; }
	}

	private static R newR(Map<String, Object> a) {
		R r = new R();
		r.acccd = s(a.get("acccd")); r.acclv = a.get("acclv") == null ? null : num(a.get("acclv")).intValue();
		r.spyn = s(a.get("spyn")); r.formnm = a.get("formnm") == null ? "" : String.valueOf(a.get("formnm"));
		r.uacccd = s(a.get("uacccd"));
		return r;
	}
	private static R textRow(String t) { R r = new R(); r.formnm = t; r.kind = "inc"; return r; }

	private static void put(R r, char col, long n, long b) {
		switch (col) {
			case 'T' -> { r.totn = n; r.totb = b; }
			case 'P' -> { r.pubn = n; r.pubb = b; }
			default -> { r.etcn = n; r.etcb = b; }
		}
	}
	private static long getN(R r, char col) { return col == 'T' ? r.totn : col == 'P' ? r.pubn : r.etcn; }
	private static long getB(R r, char col) { return col == 'T' ? r.totb : col == 'P' ? r.pubb : r.etcb; }

	/** 총계 칸 : 1000 은 0, 1999 ← 1000, 2999 ← 2000, 3998 ← 3000, 3999 ← 부채 + 자본 (dw_tmp 값) */
	private static void setTotals(List<R> rows, List<T> tmp, char col) {
		int f = fr(rows, "1000");
		if (f >= 0) put(rows.get(f), col, 0, 0);
		long[] a1 = tv(tmp, "1000"), a2 = tv(tmp, "2000"), a3 = tv(tmp, "3000");
		long nt = 0, bt = 0;
		f = fr(rows, "1999"); if (f >= 0) put(rows.get(f), col, a1[0], a1[1]);
		f = fr(rows, "2999"); if (f >= 0) { put(rows.get(f), col, a2[0], a2[1]); nt = a2[0]; bt = a2[1]; }
		f = fr(rows, "3998"); if (f >= 0) { put(rows.get(f), col, a3[0], a3[1]); nt += a3[0]; bt += a3[1]; }
		f = fr(rows, "3999"); if (f >= 0) put(rows.get(f), col, nt, bt);
	}
	private static long[] tv(List<T> tmp, String cd) {
		int f = ft(tmp, cd);
		return f < 0 ? new long[]{0, 0} : new long[]{z(tmp.get(f).ncramt), z(tmp.get(f).bcramt)};
	}

	/** 계정 금액 옮기기 : 차감 전 금액이 있으면 그것, 없으면 잔액. 차감계정 있는 계정은 음수. 3810 에 당기순이익(공익 칸) */
	private static void copyAccounts(List<R> rows, List<T> tmp, char col, long inc, long pinc) {
		for (T t : tmp) {
			String cd = t.acccd;
			int f = fr(rows, cd);
			if (f < 0) continue;
			if (Set.of("1999", "2999", "3998", "3999").contains(cd)) continue;
			long n = z(t.ndramt) > 0 ? z(t.ndramt) : z(t.ncramt);
			long b = z(t.bdramt) > 0 ? z(t.bdramt) : z(t.bcramt);
			if (col == 'P' && "3810".equals(cd)) { n += inc; b += pinc; }
			if (t.cacccd != null && !t.cacccd.isEmpty()) {
				if (n > 0) n = -n;
				if (b > 0) b = -b;
			}
			put(rows.get(f), col, n, b);
		}
	}

	/** 미처분이익잉여금(3810) 상위로 당기순이익을 더한다 (최대 4단계, 레벨 0 에서 멈춤) */
	private static void upChain(List<R> rows, String u, long inc, long pinc, char col) {
		for (int i = 0; i < 4; i++) {
			int f = fr(rows, u);
			if (f < 0) break;
			R up = rows.get(f);
			put(up, col, getN(up, col) + inc, getB(up, col) + pinc);
			u = up.uacccd;
			if (up.acclv != null && up.acclv == 0) break;
			if (u == null || u.isEmpty()) break;
		}
	}

	private long ab3810(String custcd, String spjangcd, String ymd) {
		Map<String, Object> r = sqlRunner.getRow(
			"SELECT cramt FROM tb_ab002 WHERE custcd = :c AND spjangcd = :s AND acccd = '3810' AND yymm = :ym",
			new MapSqlParameterSource().addValue("c", custcd).addValue("s", spjangcd).addValue("ym", ymd.substring(0, 4) + "12"));
		return r == null ? 0 : z(num(r.get("cramt")));
	}

	private String balflag(String custcd, String spjangcd) {
		try {
			Map<String, Object> r = sqlRunner.getRow("SELECT balflag FROM tb_xenv WHERE custcd = :c AND spjangcd = :s",
				new MapSqlParameterSource().addValue("c", custcd).addValue("s", spjangcd));
			String v = r == null ? "" : s(r.get("balflag"));
			return v.isEmpty() ? "0" : v;
		} catch (Exception e) { return "0"; }
	}

	// ─────────────────────── wf_balance ───────────────────────

	private List<T> balance(MapSqlParameterSource p, String sql) {
		List<T> tmp = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows(sql, p)) {
			T x = new T();
			x.acccd = s(r.get("acccd")); x.acclv = r.get("acclv") == null ? null : num(r.get("acclv")).intValue();
			x.drcr = s(r.get("drcr")); x.spyn = s(r.get("spyn")); x.cacccd = s(r.get("cacccd"));
			x.formnm = r.get("formnm") == null ? "" : String.valueOf(r.get("formnm"));
			x.uacccd = s(r.get("uacccd"));
			x.ndramt = num(r.get("ndramt")); x.ncramt = num(r.get("ncramt"));
			x.bdramt = num(r.get("bdramt")); x.bcramt = num(r.get("bcramt"));
			tmp.add(x);
		}
		if (tmp.isEmpty()) return tmp;

		// dw_tmp RetrieveEnd
		for (T t : tmp) if (!"1".equals(t.spyn)) { t.ndramt = 0L; t.ncramt = 0L; t.bdramt = 0L; t.bcramt = 0L; }
		for (T t : tmp) {   // 차감계정 : 원계정 금액 → 왼쪽, 차감 후 잔액 → 오른쪽
			if (t.cacccd == null || t.cacccd.isEmpty()) continue;
			int f = ft(tmp, t.cacccd);
			if (f < 0) continue;
			if (z(t.ncramt) == 0 && z(t.ndramt) == 0 && z(t.bcramt) == 0 && z(t.bdramt) == 0) continue;
			T c = tmp.get(f);
			long namt = z(t.ncramt), bamt = z(t.bcramt), ntamt = z(c.ncramt), btamt = z(c.bcramt);
			c.ndramt = ntamt; c.ncramt = 0L; c.bdramt = btamt; c.bcramt = 0L;
			t.ndramt = namt; t.ncramt = ntamt - namt; t.bdramt = bamt; t.bcramt = btamt - bamt;
		}
		for (T t : tmp) {   // 상위 합계
			if (!"1".equals(t.spyn)) continue;
			long nc = z(t.ncramt), bc = z(t.bcramt);
			String u = t.uacccd;
			for (int h = t.acclv == null ? 0 : t.acclv; h >= 0; h--) {
				int f = ft(tmp, u);
				if (f < 0 || u == null || u.isEmpty()) break;
				T up = tmp.get(f);
				up.ncramt = z(up.ncramt) + nc;
				up.bcramt = z(up.bcramt) + bc;
				u = up.uacccd;
			}
		}

		// 3998 · 3999 추가 + 총계
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd, acclv, drcr, spyn, formnm FROM TB_AC001
			 WHERE custcd = :custcd AND acccd IN ('3998', '3999') AND useyn = '1' ORDER BY acccd
			""", p)) {
			T x = new T();
			x.acccd = s(a.get("acccd")); x.acclv = a.get("acclv") == null ? null : num(a.get("acclv")).intValue();
			x.drcr = s(a.get("drcr")); x.spyn = s(a.get("spyn")); x.formnm = s(a.get("formnm")); x.cacccd = "";
			x.ndramt = 0L; x.ncramt = 0L; x.bdramt = 0L; x.bcramt = 0L;
			tmp.add(x);
		}
		long[] a1 = tv(tmp, "1000"), a2 = tv(tmp, "2000"), a3 = tv(tmp, "3000");
		long nt = 0, bt = 0;
		int f = ft(tmp, "1999"); if (f >= 0) { tmp.get(f).ncramt = a1[0]; tmp.get(f).bcramt = a1[1]; }
		f = ft(tmp, "2999"); if (f >= 0) { tmp.get(f).ncramt = a2[0]; tmp.get(f).bcramt = a2[1]; nt = a2[0]; bt = a2[1]; }
		f = ft(tmp, "3998"); if (f >= 0) { tmp.get(f).ncramt = a3[0]; tmp.get(f).bcramt = a3[1]; nt += a3[0]; bt += a3[1]; }
		f = ft(tmp, "3999"); if (f >= 0) { tmp.get(f).ncramt = nt; tmp.get(f).bcramt = bt; }
		tmp.sort(Comparator.comparing(t -> t.acccd == null ? "" : t.acccd));
		return tmp;
	}

	/** 원본 d_book20 (통합) */
	private static final String SQL_TOTAL = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		       CAST(0 AS numeric(12,0)) AS ndramt, CAST(0 AS numeric(12,0)) AS bdramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.ndramt) - SUM(A.ncramt) ELSE SUM(A.ncramt) - SUM(A.ndramt) END AS ncramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.bdramt) - SUM(A.bcramt) ELSE SUM(A.bcramt) - SUM(A.bdramt) END AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           SUM(ISNULL(B.dramt,0)) AS ndramt, SUM(ISNULL(B.cramt,0)) AS ncramt, 0 AS bdramt, 0 AS bcramt
		      FROM TB_AC001 A, TB_AB002 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND A.acccd NOT IN ('2999', '3998', '3999') AND B.yymm = LEFT(:nfrdate,4) + '00'
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, 0, 0
		      FROM TB_AC001 A WHERE A.custcd = :custcd AND A.dcpl = '1' AND A.acccd NOT IN ('2999', '3998', '3999')
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0)), 0, 0
		      FROM TB_AC001 A, TB_AA010 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND A.acccd NOT IN ('3998', '3999') AND B.spdate BETWEEN LEFT(:nfrdate,4) + '0101' AND :ntodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, TB_AB002 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND B.yymm = LEFT(:nfrdate,4) + '00' AND A.acccd NOT IN ('3998', '3999')
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		  ) A
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		""";

	/** 원본 d_book20_busi01 ({BUSI} = '1') / d_book20_busi02 ({BUSI} <> '1') : 기초는 tb_ab002busi, 전표는 TB_AA009.busipur */
	private static final String SQL_BUSI = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		       CAST(0 AS numeric(12,0)) AS ndramt, CAST(0 AS numeric(12,0)) AS bdramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.ndramt) - SUM(A.ncramt) ELSE SUM(A.ncramt) - SUM(A.ndramt) END AS ncramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.bdramt) - SUM(A.bcramt) ELSE SUM(A.bcramt) - SUM(A.bdramt) END AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           SUM(ISNULL(B.dramt,0)) AS ndramt, SUM(ISNULL(B.cramt,0)) AS ncramt, 0 AS bdramt, 0 AS bcramt
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND A.acccd NOT IN ('2999', '3998', '3999') AND B.yymm = LEFT(:nfrdate,4) + '00'
		       AND B.busipur {BUSI}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, 0, 0
		      FROM TB_AC001 A WHERE A.custcd = :custcd AND A.dcpl = '1' AND A.acccd NOT IN ('2999', '3998', '3999')
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0)), 0, 0
		      FROM TB_AC001 A, TB_AA010 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND A.acccd NOT IN ('3998', '3999') AND B.spdate BETWEEN LEFT(:nfrdate,4) + '0101' AND :ntodate
		       AND EXISTS (SELECT 1 FROM TB_AA009 H
		                    WHERE H.custcd = B.custcd AND H.spjangcd = B.spjangcd AND H.spdate = B.spdate AND H.spnum = B.spnum
		                      AND H.busipur {BUSI})
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND B.yymm = LEFT(:nfrdate,4) + '00' AND A.acccd NOT IN ('3998', '3999')
		       AND B.busipur {BUSI}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		  ) A
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		""";
}
