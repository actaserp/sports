package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 사업구분별손익계산서 · 운영성과표 (원본 w_book30 / d_book30)
 *  ue_retrieve : 계정 틀(d_book30, 손익 계정) →
 *     wf_tot1('A') d_book21          → 통합 칸(tot)
 *     wf_tot1('B') d_book30_busi01   → 공익목적사업 칸(n/bdramt)   (기초 tb_ab002busi busipur 1 · 전표 busipur 1)
 *     wf_tot1('C') d_book30_busi02   → 기타사업 칸(n/bcramt)       (기초 tb_ab002busi busipur 2 · 전표 busipur <> 1)
 *     여섯 칸 합이 0 인 줄 삭제 → wf_balance() (공익 · 기타 칸만 : 0 처리 · 차감계정 · 상위합계)
 *  wf_tot1 : 조회 + 6000 · 8000 · 8500 · 8700 줄 + 단계 이익 (당기순이익 = 세전이익 − |법인세비용|)
 */
@Slf4j
@Service
public class IncomeBizService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}

	static class R {
		String acccd, spyn, cacccd, formnm, uacccd;
		Integer acclv;
		long totn, totb, pubn, pubb, etcn, etcb;
		Map<String, Object> toMap() {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("acccd", acccd); m.put("acclv", acclv); m.put("formnm", formnm == null ? "" : formnm);
			m.put("totnamt", totn); m.put("ndramt", pubn); m.put("ncramt", etcn);
			m.put("totbamt", totb); m.put("bdramt", pubb); m.put("bcramt", etcb);
			return m;
		}
	}

	private static R fr(List<R> rows, String cd) {
		if (cd == null || cd.isEmpty()) return null;
		for (R r : rows) if (cd.equals(r.acccd)) return r;
		return null;
	}

	public Map<String, Object> read(String ntodateIn, String btodateIn) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRow("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd));
		String custcd = b == null ? "" : s(b.get("custcd"));
		String ntodate = digits(ntodateIn), btodate = digits(btodateIn);
		if (ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (btodate.length() != 8) throw new IllegalArgumentException("전기일자를 입력하세요.");

		// wf_tot1 의 기간 : 당기 1/1 ~ 당기일자, 전기 1/1 ~ 전기일자
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", ntodate.substring(0, 4) + "0101").addValue("ntodate", ntodate)
			.addValue("bfrdate", btodate.substring(0, 4) + "0101").addValue("btodate", btodate);

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("ntodate", ntodate); out.put("btodate", btodate);
		out.put("nterm", term(custcd, ntodate)); out.put("bterm", term(custcd, btodate));

		// 계정 틀 (d_book30 : 손익 계정)
		List<R> rows = new ArrayList<>();
		for (Map<String, Object> a : sqlRunner.getRows(
			"SELECT acccd, acclv, spyn, cacccd, formnm, uacccd FROM TB_AC001 WHERE custcd = :custcd AND dcpl = '2' ORDER BY acccd", p)) {
			R r = new R();
			r.acccd = s(a.get("acccd")); r.acclv = a.get("acclv") == null ? null : (int) n(a.get("acclv"));
			r.spyn = s(a.get("spyn")); r.cacccd = s(a.get("cacccd"));
			r.formnm = a.get("formnm") == null ? "" : String.valueOf(a.get("formnm")); r.uacccd = s(a.get("uacccd"));
			rows.add(r);
		}
		if (rows.isEmpty()) { out.put("rows", List.of()); return out; }

		String saleCd = saleAcc(p);
		String i7000 = i7000(p);
		fill(rows, tot1(p, IncomeTotalService.SQL, saleCd, i7000), 'T');
		fill(rows, tot1(p, SQL_BUSI.replace("{OPEN}", "= '1'").replace("{SLIP}", "= '1'"), saleCd, i7000), 'P');
		fill(rows, tot1(p, SQL_BUSI.replace("{OPEN}", "= '2'").replace("{SLIP}", "<> '1'"), saleCd, i7000), 'E');

		rows.removeIf(r -> r.totn + r.totb + r.pubn + r.pubb + r.etcn + r.etcb == 0);   // 원본 : 여섯 칸의 합이 0
		balance(rows);

		List<Map<String, Object>> list = new ArrayList<>();
		rows.forEach(r -> list.add(r.toMap()));
		out.put("rows", list);
		return out;
	}

	/** dw_3 금액(왼쪽 + 오른쪽)을 칸에 넣는다 */
	private static void fill(List<R> rows, List<Map<String, Object>> d3, char col) {
		for (Map<String, Object> m : d3) {
			R r = fr(rows, s(m.get("acccd")));
			if (r == null) continue;
			long nv = n(m.get("ndramt")) + n(m.get("ncramt")), bv = n(m.get("bdramt")) + n(m.get("bcramt"));
			switch (col) {
				case 'T' -> { r.totn = nv; r.totb = bv; }
				case 'P' -> { r.pubn = nv; r.pubb = bv; }
				default -> { r.etcn = nv; r.etcb = bv; }
			}
		}
	}

	/** wf_balance : 공익(왼쪽) · 기타(오른쪽) 칸으로 0 처리 · 차감계정 · 상위합계 (통합 칸은 그대로) */
	private static void balance(List<R> rows) {
		for (R r : rows) if (!"1".equals(r.spyn)) { r.pubn = 0; r.etcn = 0; r.pubb = 0; r.etcb = 0; }
		for (R r : rows) {
			if (r.cacccd == null || r.cacccd.isEmpty()) continue;
			R c = fr(rows, r.cacccd);
			if (c == null) continue;
			if (r.etcn == 0 && r.pubn == 0 && r.etcb == 0 && r.pubb == 0) continue;
			long namt = r.etcn, bamt = r.etcb, ntamt = c.etcn, btamt = c.etcb;
			c.pubn = ntamt; c.etcn = 0; c.pubb = btamt; c.etcb = 0;
			r.pubn = namt; r.etcn = ntamt - namt; r.pubb = bamt; r.etcb = btamt - bamt;
		}
		for (R r : rows) {
			if (!"1".equals(r.spyn)) continue;
			long pn = r.pubn, en = r.etcn, pb = r.pubb, eb = r.etcb;
			String u = r.uacccd;
			for (int h = r.acclv == null ? 0 : r.acclv; h >= 0; h--) {
				R up = fr(rows, u);
				if (up == null) break;
				up.pubn += pn; up.etcn += en; up.pubb += pb; up.etcb += eb;
				u = up.uacccd;
			}
		}
	}

	/** wf_tot1 : 조회 + 단계 이익 */
	private List<Map<String, Object>> tot1(MapSqlParameterSource p, String sql, String saleCd, String i7000) {
		List<Map<String, Object>> rows = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows(sql, p)) rows.add(new LinkedHashMap<>(r));
		if (rows.isEmpty()) return rows;
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd FROM TB_AC001 WHERE custcd = :custcd AND acccd IN ('6000', '8000', '8500', '8700') AND useyn = '1' ORDER BY acccd
			""", p)) {
			Map<String, Object> r = new LinkedHashMap<>();
			r.put("acccd", s(a.get("acccd"))); r.put("ndramt", 0L); r.put("ncramt", 0L); r.put("bdramt", 0L); r.put("bcramt", 0L);
			rows.add(r);
		}
		long[] N = new long[11], B = new long[11];
		Map<String, Object> f;
		if ((f = find(rows, saleCd)) != null) { N[1] = n(f.get("ncramt")); B[1] = n(f.get("bcramt")); }
		if ((f = find(rows, "5600")) != null) { N[2] = n(f.get("ncramt")) - n(f.get("ndramt")); B[2] = n(f.get("bcramt")) - n(f.get("bdramt")); }
		N[3] = N[1] - N[2]; B[3] = B[1] - B[2]; set(rows, "6000", N[3], B[3]);
		if (!i7000.isEmpty() && (f = find(rows, i7000)) != null) {
			N[4] = n(f.get("ncramt")) - n(f.get("ndramt")); B[4] = n(f.get("bcramt")) - n(f.get("bdramt"));
		}
		if ((f = find(rows, "7000")) != null) { N[4] += n(f.get("ncramt")) - n(f.get("ndramt")); B[4] += n(f.get("bcramt")) - n(f.get("bdramt")); }
		N[5] = N[3] - N[4]; B[5] = B[3] - B[4]; set(rows, "8000", N[5], B[5]);
		if ((f = find(rows, "8100")) != null) { N[6] = n(f.get("ncramt")) - n(f.get("ndramt")); B[6] = n(f.get("bcramt")) - n(f.get("bdramt")); }
		if ((f = find(rows, "8300")) != null) { N[7] = n(f.get("ncramt")); B[7] = n(f.get("bcramt")); }
		N[8] = N[5] + N[6] - N[7]; B[8] = B[5] + B[6] - B[7]; set(rows, "8500", N[8], B[8]);
		if ((f = find(rows, "8510")) != null) {
			N[9] = Math.abs(n(f.get("ndramt")) - n(f.get("ncramt"))); B[9] = Math.abs(n(f.get("bdramt")) - n(f.get("bcramt")));
		}
		N[10] = N[8] - N[9]; B[10] = B[8] - B[9]; set(rows, "8700", N[10], B[10]);
		return rows;
	}

	private static Map<String, Object> find(List<Map<String, Object>> rows, String cd) {
		for (Map<String, Object> r : rows) if (cd.equals(s(r.get("acccd")))) return r;
		return null;
	}
	private static void set(List<Map<String, Object>> rows, String cd, long nv, long bv) {
		Map<String, Object> r = find(rows, cd);
		if (r != null) { r.put("ncramt", nv); r.put("bcramt", bv); }
	}

	private String saleAcc(MapSqlParameterSource p) {   // 원본 open : 매출액% (없으면 5010)
		Map<String, Object> r = sqlRunner.getRows("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND accnm LIKE '매출액%' ORDER BY acccd", p).stream().findFirst().orElse(null);
		return r == null || s(r.get("acccd")).isEmpty() ? "5010" : s(r.get("acccd"));
	}
	private String i7000(MapSqlParameterSource p) {
		try {
			Map<String, Object> r = sqlRunner.getRows("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND i7000 = '1'", p).stream().findFirst().orElse(null);
			String v = r == null ? "" : s(r.get("acccd"));
			return "0".equals(v) ? "" : v;
		} catch (Exception e) { return ""; }
	}
	private String term(String custcd, String ymd) {   // gf_get_term
		try {
			Map<String, Object> r = sqlRunner.getRow(
				"SELECT TOP 1 term FROM TB_AC020 WHERE custcd = :c AND :d BETWEEN frdate AND todate ORDER BY frdate DESC",
				new MapSqlParameterSource().addValue("c", custcd).addValue("d", ymd));
			return r == null || r.get("term") == null ? "" : String.valueOf(r.get("term")).trim();
		} catch (Exception e) { return ""; }
	}

	/** 원본 d_book30_busi01 ({OPEN} = '1', {SLIP} = '1') / d_book30_busi02 ({OPEN} = '2', {SLIP} <> '1') */
	private static final String SQL_BUSI = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		       CAST(0 AS numeric(12,0)) AS ndramt, CAST(0 AS numeric(12,0)) AS bdramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.ndramt) - SUM(A.ncramt) ELSE SUM(A.ncramt) - SUM(A.ndramt) END AS ncramt,
		       CASE WHEN A.drcr = '1' THEN SUM(A.bdramt) - SUM(A.bcramt) ELSE SUM(A.bcramt) - SUM(A.bdramt) END AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, SUM(ISNULL(B.dramt,0)) AS ndramt, SUM(ISNULL(B.cramt,0)) AS ncramt, 0 AS bdramt, 0 AS bcramt
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:nfrdate,4) + '00' AND B.busipur {OPEN}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, 0, 0
		      FROM TB_AC001 A WHERE A.custcd = :custcd AND A.dcpl = '2'
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0)), 0, 0
		      FROM TB_AC001 A, TB_AA010 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.spdate BETWEEN LEFT(:nfrdate,4) + '0101' AND :ntodate
		       AND EXISTS (SELECT 1 FROM TB_AA009 H WHERE H.custcd = B.custcd AND H.spjangcd = B.spjangcd AND H.spdate = B.spdate AND H.spnum = B.spnum AND H.busipur {SLIP})
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:nfrdate,4) + '00' AND B.busipur {OPEN}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:bfrdate,4) + '00' AND B.busipur {OPEN}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, 0, 0
		      FROM TB_AC001 A WHERE A.custcd = :custcd AND A.dcpl = '2'
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, TB_AA010 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.spdate BETWEEN LEFT(:bfrdate,4) + '0101' AND :btodate
		       AND EXISTS (SELECT 1 FROM TB_AA009 H WHERE H.custcd = B.custcd AND H.spjangcd = B.spjangcd AND H.spdate = B.spdate AND H.spnum = B.spnum AND H.busipur {SLIP})
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd, 0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, tb_ab002busi B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:bfrdate,4) + '00' AND B.busipur {OPEN}
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		  ) A
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		""";
}
