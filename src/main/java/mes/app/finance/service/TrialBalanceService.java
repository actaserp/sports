package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.time.YearMonth;
import java.util.*;

/**
 * 합계잔액시산표 (원본 w_book22 / d_book22)
 *  ue_retrieve : 기준일자 → 기초(연도0000) ~ 기준일자. 당월이면 그 달 1일 ~ 말일 (원본 d_book22_mon)
 *  칸 : 차변잔액(ndramt) · 차변합계(ncramt) · 과목 · 대변합계(bdramt) · 대변잔액(bcramt)
 *  합계 줄 : 집계 계정(spyn = '1')만 더한다 (원본 Summary : sum( if ( spyn = '1', ... ))
 *
 *  ※ 원본 버그 (PB 와 숫자를 맞추려고 그대로 옮김) ─────────────────────────
 *  [1] 전표(TB_AA010) 조건  AND ( isnull(b.iwolflag,'0') <> '1' OR isnull(b.iwolflag,'0') <> '2' )
 *      OR 로 묶여 있어 어떤 값이든 항상 참 → 아무 전표도 거르지 못한다.
 *      의도 : 결산 대체 전표(이익잉여금처분 전표처리 wf_insert 가 넣는 iwolflag 1 · 2)를 시산표에서 빼는 것
 *             (wf_insert 주석 : "미처리이익잉여금은 재무제표에 반영 · 합계잔액시산표는 표시 안 됨").
 *      맞는 식 : AND isnull(b.iwolflag, '0') NOT IN ('1', '2')
 *      영향 : 결산 전표처리를 한 연도는 수입 · 비용 계정의 차변 · 대변 합계가 결산 대체 금액만큼 커지고 잔액은 0,
 *             손익(5000) · 3810 에도 결산 금액이 들어간다. 결산 전표가 없는 연도는 영향 없음.
 *  [2] 사업장 조건이 spjangcd LIKE :as_spjangcd + '%' (원본도 로그인 사업장을 넘기므로 웹은 = 로 같다)
 *  ────────────────────────────────────────────────────────────────────────
 *
 *  ※ 당월(d_book22_mon) 원본 버그 ──────────────────────────────────────────
 *  [3] 업체(custcd) · 사업장(spjangcd) 조건이 하나도 없다 (인자는 받지만 SQL 에서 안 쓴다)
 *      → 같은 DB 에 다른 업체 · 사업장 자료가 있으면 모두 섞여 합산된다.
 *      이건 다른 업체 자료가 보이는 문제라 웹은 업체 · 사업장 조건을 넣었다 (이 한 가지만 PB 와 다름).
 *      한 DB 에 한 업체 · 한 사업장만 있으면 숫자는 PB 와 같다.
 *  [4] 결산 전표 제외 방식이 누계(d_book22)와 다르다
 *      당월 : iwolflag = '1' 줄이 있는 전표 전체(spdate + spnum)를 뺀다 → 같은 전표의 3810(iwolflag 2) 줄도 빠짐
 *      누계 : 버그 [1] 때문에 아무것도 안 뺀다
 *      → 같은 달을 누계 · 당월로 보면 결산 전표 반영이 서로 다르다.
 *  [5] 당월은 기초 잔액(TB_AB001 연도0000) 블록이 주석 처리되어 있다 → 그 달 전표만 (의도된 동작으로 보임)
 *  ────────────────────────────────────────────────────────────────────────
 *  [6] wf_cacccd : 차변 계정에 차감액을 더할 때 대변잔액(bcramt)에도 같이 더한다 (아래 cacccd() 주석)
 *  TODO : 더블클릭 팝업(w_book22_pop02 / pop / pop03) 받으면 반영
 */
@Slf4j
@Service
public class TrialBalanceService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }

	public Map<String, Object> read(String ntodateIn, String flag) {
		String spjangcd = TenantContext.get();
		List<Map<String, Object>> bl = sqlRunner.getRows("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s", new MapSqlParameterSource("s", spjangcd));
		Map<String, Object> b = bl.isEmpty() ? null : bl.get(0);
		String custcd = b == null ? "" : s(b.get("custcd"));
		String ntodate = digits(ntodateIn);
		if (ntodate.length() != 8) throw new IllegalArgumentException("기준일자를 입력하세요.");
		boolean mon = "1".equals(flag);
		String nfrdate = ntodate.substring(0, 4) + "0000";
		if (mon) {
			nfrdate = ntodate.substring(0, 6) + "01";
			YearMonth ym = YearMonth.of(Integer.parseInt(ntodate.substring(0, 4)), Integer.parseInt(ntodate.substring(4, 6)));
			ntodate = ntodate.substring(0, 6) + String.format("%02d", ym.lengthOfMonth());
		}
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", nfrdate).addValue("ntodate", ntodate);
		List<Map<String, Object>> rows = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows(mon ? SQL_MON : SQL, p)) {
			Map<String, Object> m = new LinkedHashMap<>(r);
			for (String k : new String[]{"ndramt", "ncramt", "bdramt", "bcramt"}) m.put(k, n(r.get(k)));
			rows.add(m);
		}
		// 원본 dw_1 RetrieveEnd : 아래 줄부터 위로, 차감계정(cacccd)이 있는 줄마다 wf_cacccd
		for (int i = rows.size() - 1; i >= 0; i--) {
			if (!s(rows.get(i).get("cacccd")).isEmpty()) cacccd(rows, i);
		}

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b == null ? "" : s(b.get("spjangnm")));
		out.put("nfrdate", nfrdate); out.put("ntodate", ntodate); out.put("mon", mon);
		out.put("rows", rows);
		return out;
	}

	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}
	private static Map<String, Object> find(List<Map<String, Object>> rows, String cd) {
		for (Map<String, Object> r : rows) if (cd.equals(s(r.get("acccd")))) return r;
		return null;
	}

	/**
	 * 원본 wf_cacccd(row) : 차감계정 줄의 금액을 차감 대상 계정부터 상위로 올라가며 (최대 10단계, 레벨 0 까지) 더한다.
	 *  더하는 곳은 집계 계정이 아닌 줄(spyn = '0')만.
	 *   대상이 차변 계정(drcr 1) : 차변잔액 += 차감줄 대변잔액,  대변잔액 += 차감줄 대변잔액
	 *   대상이 대변 계정(drcr 2) : 대변잔액 += 차감줄 차변잔액
	 *  ※ 원본 그대로. 차변 계정인데 대변잔액에도 더하는 부분은 의도가 분명하지 않음 (원본 버그 의심 [6])
	 */
	private static void cacccd(List<Map<String, Object>> rows, int row) {
		Map<String, Object> me = rows.get(row);
		long c2 = n(me.get("bcramt")), d2 = n(me.get("ndramt"));
		String cd = s(me.get("cacccd"));
		for (int h = 1; h <= 10; h++) {
			Map<String, Object> f = find(rows, cd);
			if (f == null) return;
			long acclv = n(f.get("acclv"));
			String uaccd = s(f.get("uacccd"));
			long c1 = n(f.get("bcramt")), d1 = n(f.get("ndramt"));
			if ("0".equals(s(f.get("spyn")))) {
				if ("1".equals(s(f.get("drcr")))) {
					f.put("ndramt", d1 + c2);
					f.put("bcramt", c1 + c2);
				} else {
					f.put("bcramt", c1 + d2);
				}
			}
			acclv--;
			if (acclv < 0) return;
			cd = uaccd;
		}
	}

	/** 원본 d_book22_mon (버그 [4] 그대로, [3] 만 업체 · 사업장 조건 추가) */
	private static final String SQL_MON = """
		SELECT * FROM (
		  SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		         SUM(A.ndramt) AS ndramt, SUM(A.ncramt) AS ncramt, SUM(A.bdramt) AS bdramt, SUM(A.bcramt) AS bcramt
		    FROM (
		      SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		             CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt,
		             B.dramt AS ncramt, B.cramt AS bdramt,
		             CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		        FROM TB_AC001 A WITH (NOLOCK), TB_AB001 B WITH (NOLOCK)
		       WHERE A.custcd = B.custcd AND A.acccd = B.acccd
		         AND B.custcd = :custcd AND B.spjangcd = :spjangcd      -- 원본 버그 [3] : 원본에는 없음
		         AND B.yymmdd BETWEEN :nfrdate AND :ntodate AND B.acccd NOT IN ('9500') AND A.spyn = '0'
		    ) A
		   WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		   GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd

		  UNION ALL

		  SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		         SUM(A.ndramt), SUM(A.ncramt), SUM(A.bdramt), SUM(A.bcramt)
		    FROM (
		      SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		             CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt,
		             B.dramt AS ncramt, B.cramt AS bdramt,
		             CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		        FROM TB_AC001 A WITH (NOLOCK), TB_AA010 B WITH (NOLOCK)
		       WHERE A.custcd = B.custcd AND A.acccd = B.acccd
		         AND B.custcd = :custcd AND B.spjangcd = :spjangcd      -- 원본 버그 [3] : 원본에는 없음
		         AND B.spdate BETWEEN :nfrdate AND :ntodate AND B.acccd NOT IN ('9500') AND A.spyn = '1'
		         -- 원본 버그 [4] : 결산(iwolflag 1) 줄이 있는 전표는 통째로 뺀다
		         AND B.spdate + B.spnum NOT IN (SELECT spdate + spnum FROM TB_AA010
		                                         WHERE custcd = :custcd AND spjangcd = :spjangcd
		                                           AND spdate BETWEEN :nfrdate AND :ntodate AND iwolflag = '1')
		    ) A
		   WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		   GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		) T
		 ORDER BY T.acccd
		""";

	/** 원본 d_book22 (버그 [1] 포함, 그대로) */
	private static final String SQL = """
		SELECT * FROM (
		  SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		         SUM(A.ndramt) AS ndramt, SUM(A.ncramt) AS ncramt, SUM(A.bdramt) AS bdramt, SUM(A.bcramt) AS bcramt
		    FROM (
		      SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		             CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt,
		             B.dramt AS ncramt, B.cramt AS bdramt,
		             CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		        FROM TB_AC001 A WITH (NOLOCK), TB_AB001 B WITH (NOLOCK)
		       WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		         AND B.yymmdd BETWEEN :nfrdate AND :ntodate AND B.acccd NOT IN ('9500') AND A.spyn = '0'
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
		                 CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt,
		                 B.dramt AS ncramt, B.cramt AS bdramt,
		                 CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		            FROM TB_AC001 A WITH (NOLOCK), TB_AB001 B WITH (NOLOCK)
		           WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		             AND B.yymmdd = LEFT(:nfrdate, 4) + '0000' AND B.acccd NOT IN ('9500') AND A.spyn = '1'
		        ) A
		       WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		       GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd

		      UNION ALL

		      SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		             SUM(A.ndramt), SUM(A.ncramt), SUM(A.bdramt), SUM(A.bcramt)
		        FROM (
		          SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		                 CASE WHEN A.drcr = '1' THEN B.dramt - B.cramt ELSE 0 END AS ndramt,
		                 B.dramt AS ncramt, B.cramt AS bdramt,
		                 CASE WHEN A.drcr = '2' THEN B.cramt - B.dramt ELSE 0 END AS bcramt
		            FROM TB_AC001 A WITH (NOLOCK), TB_AA010 B WITH (NOLOCK)
		           WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		             AND B.spdate BETWEEN :nfrdate AND :ntodate AND B.acccd NOT IN ('9500') AND A.spyn = '1'
		             -- 원본 버그 [1] : 항상 참 (의도는 NOT IN ('1', '2')). PB 와 맞추려고 그대로 둔다
		             AND (ISNULL(B.iwolflag, '0') <> '1' OR ISNULL(B.iwolflag, '0') <> '2')
		        ) A
		       WHERE NOT (ndramt = 0 AND ncramt = 0 AND bdramt = 0 AND bcramt = 0)
		       GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    ) Z
		   GROUP BY Z.acccd, Z.acclv, Z.drcr, Z.spyn, Z.cacccd, Z.formnm, Z.uacccd
		) T
		 ORDER BY T.acccd
		""";
}
