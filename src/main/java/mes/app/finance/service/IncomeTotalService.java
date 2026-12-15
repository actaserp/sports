package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 통합손익계산서 (원본 w_book21 / d_book21 · d_book21_vat)
 *  ue_retrieve : 조회 → 6000 · 8000 · 8500 · 8700 줄 추가 → 단계 이익 계산 → 계정코드 순
 *   매출총이익(6000) = 매출액(매출액% · 세입수입% 계정, 없으면 5010) − 매출원가(5600)
 *   영업이익(8000)   = 매출총이익 − 판매비와관리비(7000, i7000 = '1' 계정이 있으면 더함)
 *   세전이익(8500)   = 영업이익 + 영업외수익(8100) − 영업외비용(8300)
 *   당기순이익(8700) = 세전이익 − |법인세비용(8510)|
 *  금액 칸 : 하위 계정(레벨 1 이상)은 왼쪽(ndramt/bdramt), 대분류(레벨 0)는 오른쪽(ncramt/bcramt)
 */
@Slf4j
@Service
public class IncomeTotalService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}

	public Map<String, Object> read(String nfr, String nto, String bfr, String bto, String monchk, String vatflag) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRow("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd));
		String custcd = b == null ? "" : s(b.get("custcd"));
		String nfrdate = digits(nfr), ntodate = digits(nto), bfrdate = digits(bfr), btodate = digits(bto);
		if (nfrdate.length() != 8 || ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (bfrdate.length() != 8 || btodate.length() != 8) throw new IllegalArgumentException("전기일자를 입력하세요.");
		boolean month = "1".equals(monchk);
		if (!month) bfrdate = bfrdate.substring(0, 4) + "0000";   // 당월조회가 아니면 전기는 기초부터

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", nfrdate).addValue("ntodate", ntodate)
			.addValue("bfrdate", bfrdate).addValue("btodate", btodate);

		List<Map<String, Object>> rows = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows("1".equals(vatflag) ? SQL_VAT : SQL, p)) rows.add(new LinkedHashMap<>(r));

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("nfrdate", nfrdate); out.put("ntodate", ntodate);
		out.put("bfrdate", bfrdate); out.put("btodate", btodate);
		out.put("nterm", term(custcd, ntodate));
		out.put("bterm", term(custcd, btodate));
		if (rows.isEmpty()) { out.put("rows", rows); return out; }

		// 6000 · 8000 · 8500 · 8700 줄 추가
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd, acclv, drcr, spyn, formnm, lossnm FROM TB_AC001
			 WHERE custcd = :custcd AND acccd IN ('6000', '8000', '8500', '8700') AND useyn = '1' ORDER BY acccd
			""", p)) {
			Map<String, Object> r = new LinkedHashMap<>(a);
			r.put("ndramt", 0L); r.put("ncramt", 0L); r.put("bdramt", 0L); r.put("bcramt", 0L);
			rows.add(r);
		}

		// 매출액 계정
		Map<String, Object> sa = sqlRunner.getRow("""
			SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND (accnm LIKE '매출액%' OR accnm LIKE '세입수입%') ORDER BY acccd
			""", p);
		String saleCd = sa == null || s(sa.get("acccd")).isEmpty() ? "5010" : s(sa.get("acccd"));

		long[] N = new long[11], B = new long[11];
		Map<String, Object> f;
		if ((f = find(rows, saleCd)) != null) { N[1] = n(f.get("ncramt")); B[1] = n(f.get("bcramt")); }
		if ((f = find(rows, "5600")) != null) {
			if (n(f.get("ndramt")) != 0) { N[2] = n(f.get("ndramt")); B[2] = n(f.get("bdramt")); }
			else { N[2] = n(f.get("ncramt")); B[2] = n(f.get("bcramt")); }
		}
		N[3] = N[1] - N[2]; B[3] = B[1] - B[2];
		set(rows, "6000", N[3], B[3]);

		String i7000 = "";
		try {
			Map<String, Object> r = sqlRunner.getRows("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND i7000 = '1'", p).stream().findFirst().orElse(null);
			i7000 = r == null ? "" : s(r.get("acccd"));
		} catch (Exception e) { /* i7000 컬럼이 없는 DB */ }
		if (!i7000.isEmpty() && !"0".equals(i7000) && (f = find(rows, i7000)) != null) {
			N[4] = n(f.get("ncramt")) - n(f.get("ndramt")); B[4] = n(f.get("bcramt")) - n(f.get("bdramt"));
		}
		if ((f = find(rows, "7000")) != null) {
			N[4] += n(f.get("ncramt")) - n(f.get("ndramt")); B[4] += n(f.get("bcramt")) - n(f.get("bdramt"));
		}
		N[5] = N[3] - N[4]; B[5] = B[3] - B[4];
		set(rows, "8000", N[5], B[5]);

		if ((f = find(rows, "8100")) != null) { N[6] = n(f.get("ncramt")) - n(f.get("ndramt")); B[6] = n(f.get("bcramt")) - n(f.get("bdramt")); }
		if ((f = find(rows, "8300")) != null) { N[7] = n(f.get("ncramt")); B[7] = n(f.get("bcramt")); }
		N[8] = N[5] + N[6] - N[7]; B[8] = B[5] + B[6] - B[7];
		set(rows, "8500", N[8], B[8]);

		if ((f = find(rows, "8510")) != null) {
			N[9] = Math.abs(n(f.get("ndramt")) - n(f.get("ncramt")));
			B[9] = Math.abs(n(f.get("bdramt")) - n(f.get("bcramt")));
		}
		N[10] = N[8] - N[9]; B[10] = B[8] - B[9];
		set(rows, "8700", N[10], B[10]);

		rows.sort(Comparator.comparing(r -> s(r.get("acccd"))));
		out.put("rows", rows);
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

	private static Map<String, Object> find(List<Map<String, Object>> rows, String cd) {
		for (Map<String, Object> r : rows) if (cd.equals(s(r.get("acccd")))) return r;
		return null;
	}
	private static void set(List<Map<String, Object>> rows, String cd, long nv, long bv) {
		Map<String, Object> r = find(rows, cd);
		if (r != null) { r.put("ncramt", nv); r.put("bcramt", bv); }
	}

	/** 원본 d_book21 */
	// 사업구분별손익계산서(wf_tot1 'A')도 쓴다
	static final String SQL = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm,
		  CASE WHEN A.acclv > 0 THEN CASE WHEN A.drcr='1' THEN SUM(A.ndramt) - SUM(A.ncramt) ELSE SUM(A.ncramt) - SUM(A.ndramt) END ELSE 0 END AS ndramt,
		  CASE WHEN A.acclv = 0 THEN CASE WHEN A.drcr='1' THEN SUM(A.ndramt) - SUM(A.ncramt) ELSE SUM(A.ncramt) - SUM(A.ndramt) END ELSE 0 END AS ncramt,
		  CASE WHEN A.acclv > 0 THEN CASE WHEN A.drcr='1' THEN SUM(A.bdramt) - SUM(A.bcramt) ELSE SUM(A.bcramt) - SUM(A.bdramt) END ELSE 0 END AS bdramt,
		  CASE WHEN A.acclv = 0 THEN CASE WHEN A.drcr='1' THEN SUM(A.bdramt) - SUM(A.bcramt) ELSE SUM(A.bcramt) - SUM(A.bdramt) END ELSE 0 END AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, SUM(B.dramt) AS ndramt, SUM(B.cramt) AS ncramt, 0 AS bdramt, 0 AS bcramt
		      FROM TB_AC001 A, TB_AB002 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:nfrdate,4) + '00' AND B.iweol_gubun = '01'
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		    UNION
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, SUM(B.dramt), SUM(B.cramt), 0, 0
		      FROM TB_AC001 A, TB_AB001 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymmdd BETWEEN :nfrdate AND :ntodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		    UNION
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, 0, 0, SUM(B.dramt), SUM(B.cramt)
		      FROM TB_AC001 A, TB_AB002 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymm = LEFT(:nfrdate,4) + '00' AND B.iweol_gubun = '01'
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		    UNION
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, 0, 0, SUM(B.dramt), SUM(B.cramt)
		      FROM TB_AC001 A, TB_AB001 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymmdd BETWEEN :bfrdate AND :btodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		  ) A
		 WHERE NOT (A.ndramt = 0 AND A.ncramt = 0 AND A.bdramt = 0 AND A.bcramt = 0)
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		 ORDER BY A.acccd
		""";

	/** 부가세 (원본 d_book21_vat 로 보이는 SQL : 차변 + 대변 합) */
	private static final String SQL_VAT = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm,
		  CASE WHEN A.acclv > 0 THEN SUM(A.ndramt) + SUM(A.ncramt) ELSE 0 END AS ndramt,
		  CASE WHEN A.acclv = 0 THEN SUM(A.ndramt) + SUM(A.ncramt) ELSE 0 END AS ncramt,
		  CASE WHEN A.acclv > 0 THEN SUM(A.bdramt) + SUM(A.bcramt) ELSE 0 END AS bdramt,
		  CASE WHEN A.acclv = 0 THEN SUM(A.bdramt) + SUM(A.bcramt) ELSE 0 END AS bcramt
		  FROM (
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, SUM(B.dramt) AS ndramt, SUM(B.cramt) AS ncramt, 0 AS bdramt, 0 AS bcramt
		      FROM TB_AC001 A, TB_AB001 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymmdd BETWEEN :nfrdate AND :ntodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm, 0, 0, SUM(B.dramt), SUM(B.cramt)
		      FROM TB_AC001 A, TB_AB001 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '2' AND B.yymmdd BETWEEN :bfrdate AND :btodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		  ) A
		 WHERE NOT (A.ndramt = 0 AND A.ncramt = 0 AND A.bdramt = 0 AND A.bcramt = 0)
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.formnm, A.lossnm
		""";
}
