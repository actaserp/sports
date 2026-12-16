package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 통합운영성과표 (원본 w_book25) — 사업구분별운영성과표 인쇄 형식 Ⅱ 에도 쓴다
 *
 *  dw_1 은 DB 조회 없이 스크립트가 줄을 만든다 (ue_retrieve).
 *  칸 : formnm 과목 | ndramt 당기금액(계정 줄) | ncramt 당기금액(소제목 · 대분류 합계) | bdramt · bcramt 전기금액
 *
 *  ※ dw_3 · dw_4 의 DataObject 를 스크립트에서 지정하지 않는다 (컨트롤 속성). 아래는 추정 ─────────────────
 *     dw_3 = ds_book25        : 인자 4개(업체 · 사업장 · 시작 · 끝) · 칸 이름이 스크립트와 같다
 *     dw_4 : 원본은 인자 4개로 조회하지만 맞는 DW 를 확인하지 못함 (d_book22_son 은 인자 5개).
 *            사용자 결정(2026-12-16)으로 dw_4 조회는 제외 → 사업외수익 · 사업외비용 줄은 0 (계정 줄 없음)
 *     PB 형식 Ⅱ 미리보기(2026-12-16, 사업외 0 인 자료)와 금액 일치 확인
 *  ────────────────────────────────────────────────────────────────────────────────
 *
 *  ※ 원본 버그 (PB 와 같게 그대로 옮김) ───────────────────────────────────────────
 *  [1] 전기 칸(bdramt · bcramt)을 채우는 코드가 없다 (wf_incom() 호출이 주석) → 전기는 항상 빈칸
 *  [2] 재원 소제목 합계 : dw_1.Find(.., 1, llRowcnt[1]) 로 「dw_3 건수」까지만 찾는다
 *      → 화면 줄 수가 더 많아지면 뒤쪽 재원 소제목에 합계가 안 들어간다
 *  [3] 사업수익 합계(ld_namt)와 소제목 합계는 a_cramt 만 더한다 (칸에는 a_cramt 가 0 이면 a_dramt)
 *  [4] 비용 계정이 모두 0 이어도 「사 업 비 용」 줄은 생긴다 (첫 비용 줄을 만나면 만들고, 0 인 계정은 건너뜀)
 *  [5] ds_book25 : 수익 쪽 B.spjangcd = B.spjangcd (항상 참) · 수익 쪽 it2cd 연결 없음 ·
 *      결산 대체전표(iwolflag) 미제외 · mssecnm 하위조회에 custcd 없음
 *  ────────────────────────────────────────────────────────────────────────────────
 *  정렬 : ds_book25 DW 정렬 설정 mssec A, acccd A (확인함) → ORDER BY Z.mssec, Z.acccd
 */
@Slf4j
@Service
public class OperatingTotalService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String sn(Object o) { return o == null ? null : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}
	private static boolean left(String v, String p) { return v != null && v.startsWith(p); }

	private static Map<String, Object> row(List<Map<String, Object>> dw1) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (String k : new String[]{"acccd", "acclv", "uacccd", "formnm", "ndramt", "ncramt", "bdramt", "bcramt"}) m.put(k, null);
		dw1.add(m);
		return m;
	}

	public Map<String, Object> read(String ntodateIn, String btodateIn) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRows("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd)).stream().findFirst().orElse(null);
		String custcd = b == null ? "" : s(b.get("custcd"));
		String ntodate = digits(ntodateIn), btodate = digits(btodateIn);
		if (ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (btodate.length() != 8) btodate = (Integer.parseInt(ntodate.substring(0, 4)) - 1) + "1231";

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", ntodate.substring(0, 4) + "0101").addValue("ntodate", ntodate)
			.addValue("busipur", "%");

		List<Map<String, Object>> dw3 = sqlRunner.getRows(SQL_BOOK25, p);
		if (dw3.isEmpty()) throw new IllegalStateException("자료가 없습니다.");
		// dw_4.Retrieve(custcd, spjangcd, 시작, 끝) 는 제외 (사용자 결정 2026-12-16) → 사업외수익 · 비용 계정 줄 없음, 합계 0
		List<Map<String, Object>> dw4 = new ArrayList<>();

		List<Map<String, Object>> dw1 = new ArrayList<>();
		int cnt3dw = dw3.size();

		Map<String, Object> g1 = row(dw1);
		g1.put("formnm", "사 업 수 익"); g1.put("acccd", "500A"); g1.put("acclv", 0);
		Map<String, Object> g2 = null;

		int cnt1 = 0;
		long namt = 0, bamt = 0;
		String tmpMsnm = "", tmpAcc = "";
		for (Map<String, Object> r : dw3) {
			String msnm = sn(r.get("mssecnm")), acc = s(r.get("acccd"));
			if (msnm != null && tmpMsnm != null && !msnm.equals(tmpMsnm) && left(acc, "5")) {
				cnt1++;
				Map<String, Object> m = row(dw1);
				m.put("formnm", "    " + cnt1 + ". " + msnm + "  수익");
				m.put("acccd", "500A" + cnt1); m.put("uacccd", "500A"); m.put("acclv", 1);
			} else if ((left(tmpAcc, "5") || "".equals(tmpAcc)) && left(acc, "7")) {
				g2 = row(dw1);
				g2.put("formnm", "사 업 비 용"); g2.put("acccd", "700A"); g2.put("acclv", 0);
			}
			if (left(acc, "5")) {
				Map<String, Object> m = row(dw1);
				m.put("formnm", "       " + s(r.get("formnm")));
				m.put("acccd", acc);
				m.put("ndramt", n(r.get("a_cramt")) != 0 ? n(r.get("a_cramt")) : n(r.get("a_dramt")));
				m.put("uacccd", "500A" + cnt1); m.put("acclv", 2);
				// 버그 [2] : dw_3 건수(cnt3dw) 줄까지만 찾는다
				String hd = "500A" + cnt1;
				for (int i = 0; i < Math.min(cnt3dw, dw1.size()); i++) {
					if (hd.equals(dw1.get(i).get("acccd"))) {
						dw1.get(i).put("ncramt", n(dw1.get(i).get("ncramt")) + n(r.get("a_cramt")));   // 버그 [3]
						break;
					}
				}
				namt += n(r.get("a_cramt"));
			} else if (left(acc, "7")) {
				long td = n(r.get("b_dramt")) - n(r.get("b_cramt"));
				if (td != 0) {
					Map<String, Object> m = row(dw1);
					m.put("formnm", "       " + s(r.get("formnm")));
					m.put("acccd", acc); m.put("ndramt", td); m.put("uacccd", "700A"); m.put("acclv", 1);
					bamt += td;
				}
			}
			tmpMsnm = msnm; tmpAcc = acc;
		}
		g1.put("ncramt", namt);
		if (g2 != null) g2.put("ncramt", bamt);

		long amt1 = namt - bamt;
		Map<String, Object> m;
		m = row(dw1); m.put("formnm", "사 업 이 익"); m.put("acccd", "800A"); m.put("acclv", 0); m.put("ncramt", amt1);

		Map<String, Object> g3 = row(dw1);
		g3.put("formnm", "사 업 외 수 익"); g3.put("acccd", "810A"); g3.put("acclv", 0); g3.put("ncramt", 0L);
		long sum = 0; int c = 1;
		for (Map<String, Object> r : dw4) {
			String acc = sn(r.get("acccd"));
			if (left(acc, "81")) {
				m = row(dw1);
				m.put("formnm", "    " + c + ". " + s(r.get("formnm")));
				m.put("acccd", acc); m.put("ndramt", n(r.get("bcramt"))); m.put("uacccd", "810A"); m.put("acclv", 1);
				sum += n(r.get("bcramt")); c++;
			}
		}
		g3.put("ncramt", sum);
		amt1 += sum;

		Map<String, Object> g4 = row(dw1);
		g4.put("formnm", "사 업 외 비 용"); g4.put("acccd", "830A"); g4.put("acclv", 0); g4.put("ncramt", 0L);
		sum = 0; c = 1;
		for (Map<String, Object> r : dw4) {
			String acc = sn(r.get("acccd"));
			if (left(acc, "83")) {
				m = row(dw1);
				m.put("formnm", "    " + c + ". " + s(r.get("formnm")));
				m.put("acccd", acc); m.put("ndramt", n(r.get("ndramt"))); m.put("uacccd", "830A"); m.put("acclv", 1);
				sum += n(r.get("ndramt")); c++;
			}
		}
		g4.put("ncramt", sum);
		amt1 -= sum;

		m = row(dw1); m.put("formnm", "당 기 순 이 익"); m.put("acccd", "900A"); m.put("acclv", 0); m.put("ncramt", amt1);

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("ntodate", ntodate); out.put("btodate", btodate);
		out.put("nterm", term(custcd, ntodate)); out.put("bterm", term(custcd, btodate));
		out.put("rows", dw1);
		return out;
	}

	private String term(String custcd, String ymd) {   // gf_get_term
		try {
			Map<String, Object> r = sqlRunner.getRows(
				"SELECT TOP 1 term FROM TB_AC020 WHERE custcd = :c AND :d BETWEEN frdate AND todate ORDER BY frdate DESC",
				new MapSqlParameterSource().addValue("c", custcd).addValue("d", ymd)).stream().findFirst().orElse(null);
			return r == null || r.get("term") == null ? "" : String.valueOf(r.get("term")).trim();
		} catch (Exception e) { return ""; }
	}

	/** 원본 ds_book25 (사업구분 조건 없음, TB_AA009 연결 없음) */
	private static final String SQL_BOOK25 = """
		SELECT Z.mssecnm, Z.mssec, Z.formnm, Z.acccd,
		       SUM(Z.a_dramt) AS a_dramt, SUM(Z.a_cramt) AS a_cramt, SUM(Z.b_dramt) AS b_dramt, SUM(Z.b_cramt) AS b_cramt
		  FROM (
		    SELECT (SELECT mssecnm FROM tb_x0005 WHERE mssec = a.mssec) AS mssecnm, a.mssec, D.formnm, B.acccd,
		           SUM(A.dramt) AS a_dramt, SUM(A.cramt) AS a_cramt, 0 AS b_dramt, 0 AS b_cramt
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D
		     WHERE A.custcd = B.custcd
		       AND B.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '5'
		       AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		     GROUP BY B.acccd, D.formnm, a.mssec
		    UNION ALL
		    SELECT '' AS mssecnm, '999' AS mssec, D.formnm, B.acccd,
		           0 AS a_dramt, 0 AS a_cramt, SUM(A.dramt) AS b_dramt, SUM(A.cramt) AS b_cramt
		      FROM TB_AA010 A, TB_AC001_02 B, TB_AC001_01 D
		     WHERE A.custcd = B.custcd AND A.spjangcd = B.spjangcd
		       AND A.acccd = B.orgacccd AND A.it1cd = B.it1cd AND A.it2cd = B.it2cd AND B.acccd = D.acccd
		       AND LEFT(B.acccd, 1) = '7'
		       AND a.custcd = :custcd AND a.spjangcd = :spjangcd
		       AND A.spdate BETWEEN :nfrdate AND :ntodate
		     GROUP BY B.acccd, D.formnm
		  ) Z
		 GROUP BY Z.acccd, Z.formnm, Z.mssec, Z.mssecnm
		 ORDER BY Z.mssec, Z.acccd
		""";
}
