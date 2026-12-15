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
 * 통합재무상태표 (원본 w_book20 / d_book20)
 *  - ue_retrieve      : 기간 · 조회 · 3998/3999 행 추가 · 총계(1999/2999/3998/3999) · 정렬 · 0 행 삭제
 *  - dw_1 RetrieveEnd : 집계 안 하는 계정 0 · 차감계정 · 상위계정 합계
 *  - wf_incom         : 당기순이익 = 자산총계 − 부채와자본총계 → 3810 · 3998 · 3999 · 3810 상위에 더하고 [당기순이익] 줄 추가
 *
 * 금액 칸 : ndramt/bdramt = 차감 전 원계정 금액(왼쪽 칸), ncramt/bcramt = 잔액(오른쪽 칸)
 */
@Slf4j
@Service
public class BalanceTotalService {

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

	public Map<String, String> biz() {
		Map<String, Object> r = sqlRunner.getRow("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", TenantContext.get()));
		Map<String, String> m = new HashMap<>();
		m.put("spjangcd", TenantContext.get());
		m.put("custcd", r == null ? "" : s(r.get("custcd")));
		m.put("spjangnm", r == null ? "" : s(r.get("spjangnm")));
		return m;
	}

	/** 화면 한 줄 */
	static class Row {
		String acccd, drcr, spyn, cacccd, formnm, uacccd;
		Integer acclv;
		Long ndramt, ncramt, bdramt, bcramt;
		String kind = "";   // "" 일반 / "inc" 당기순이익 줄 / "sub" 차감계정 이름 줄

		Map<String, Object> toMap() {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("acccd", acccd); m.put("acclv", acclv); m.put("drcr", drcr); m.put("spyn", spyn);
			m.put("cacccd", cacccd); m.put("uacccd", uacccd); m.put("formnm", formnm == null ? "" : formnm);
			m.put("ndramt", ndramt); m.put("ncramt", ncramt); m.put("bdramt", bdramt); m.put("bcramt", bcramt);
			m.put("kind", kind);
			return m;
		}
	}

	private static int find(List<Row> rows, String acccd) {
		if (acccd == null || acccd.isEmpty()) return -1;
		for (int i = 0; i < rows.size(); i++) if (acccd.equals(rows.get(i).acccd)) return i;
		return -1;
	}

	private static void sortByAcccd(List<Row> rows) {   // 안정 정렬 (같은 코드면 들어간 순서 유지)
		rows.sort(Comparator.comparing(r -> r.acccd == null ? "" : r.acccd));
	}

	public Map<String, Object> read(String ntodateIn, String btodateIn) {
		Map<String, String> b = biz();
		String custcd = b.get("custcd"), spjangcd = b.get("spjangcd");
		String ntodate = digits(ntodateIn), btodate = digits(btodateIn);
		if (ntodate.length() != 8) throw new IllegalArgumentException("당기일자를 입력하세요.");
		if (btodate.length() != 8) throw new IllegalArgumentException("전기일자를 입력하세요.");

		String nfrdate = ntodate.substring(0, 4) + "0000";
		String bfrdate = btodate.substring(0, 4) + "0000";

		// 전잔액 등록 연도가 당기 연도면 전기 시작 = 당기 시작
		Map<String, Object> basic = sqlRunner.getRow("""
			SELECT TOP 1 yymm FROM tb_ab002
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND SUBSTRING(yymm, 5, 2) = '00' AND iweol_gubun = '01'
			""", new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd));
		String basicyymm = basic == null ? "" : s(basic.get("yymm"));
		if (basicyymm.length() >= 4 && basicyymm.substring(0, 4).equals(nfrdate.substring(0, 4))) bfrdate = nfrdate;

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", nfrdate).addValue("ntodate", ntodate)
			.addValue("bfrdate", bfrdate).addValue("btodate", btodate);

		List<Row> rows = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows(SQL, p)) {
			Row x = new Row();
			x.acccd = s(r.get("acccd")); x.acclv = r.get("acclv") == null ? null : num(r.get("acclv")).intValue();
			x.drcr = s(r.get("drcr")); x.spyn = s(r.get("spyn")); x.cacccd = s(r.get("cacccd"));
			x.formnm = r.get("formnm") == null ? "" : String.valueOf(r.get("formnm"));
			x.uacccd = s(r.get("uacccd"));
			x.ndramt = num(r.get("ndramt")); x.ncramt = num(r.get("ncramt"));
			x.bdramt = num(r.get("bdramt")); x.bcramt = num(r.get("bcramt"));
			rows.add(x);
		}

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", b.get("spjangnm"));
		out.put("ntodate", ntodate);
		out.put("btodate", btodate);
		out.put("nterm", term(custcd, ntodate));
		out.put("bterm", term(custcd, btodate));
		if (rows.isEmpty()) { out.put("rows", List.of()); return out; }

		retrieveEnd(rows);

		// ── ue_retrieve : 3998 · 3999 행 추가 (1999 · 2999 는 건너뜀) ──
		for (Map<String, Object> a : sqlRunner.getRows("""
			SELECT acccd, acclv, drcr, spyn, formnm FROM TB_AC001
			 WHERE custcd = :custcd AND acccd IN ('1999', '2999', '3998', '3999') AND useyn = '1' ORDER BY acccd
			""", p)) {
			String cd = s(a.get("acccd"));
			if ("1999".equals(cd) || "2999".equals(cd)) continue;
			Row x = new Row();
			x.acccd = cd; x.acclv = a.get("acclv") == null ? null : num(a.get("acclv")).intValue();
			x.drcr = s(a.get("drcr")); x.spyn = s(a.get("spyn"));
			x.formnm = a.get("formnm") == null ? "" : String.valueOf(a.get("formnm"));
			x.ndramt = 0L; x.ncramt = 0L; x.bdramt = 0L; x.bcramt = 0L;
			rows.add(x);
		}

		// 총계 : 1999 ← 1000, 2999 ← 2000, 3998 ← 3000, 3999 ← 부채 + 자본
		long ntamt = 0, btamt = 0;
		int f = find(rows, "1000");
		long namt = f >= 0 ? z(rows.get(f).ncramt) : 0, bamt = f >= 0 ? z(rows.get(f).bcramt) : 0;
		f = find(rows, "1999");
		if (f >= 0) { rows.get(f).ncramt = namt; rows.get(f).bcramt = bamt; }

		f = find(rows, "2000");
		namt = f >= 0 ? z(rows.get(f).ncramt) : 0; bamt = f >= 0 ? z(rows.get(f).bcramt) : 0;
		f = find(rows, "2999");
		if (f >= 0) { rows.get(f).ncramt = namt; rows.get(f).bcramt = bamt; ntamt = namt; btamt = bamt; }

		f = find(rows, "3000");
		namt = f >= 0 ? z(rows.get(f).ncramt) : 0; bamt = f >= 0 ? z(rows.get(f).bcramt) : 0;
		f = find(rows, "3998");
		if (f >= 0) { rows.get(f).ncramt = namt; rows.get(f).bcramt = bamt; ntamt += namt; btamt += bamt; }

		f = find(rows, "3999");
		if (f >= 0) { rows.get(f).ncramt = ntamt; rows.get(f).bcramt = btamt; }

		sortByAcccd(rows);

		incom(rows, custcd, spjangcd, ntodate, btodate);

		// 금액이 모두 0 인 줄 삭제 (자산 0~2 레벨, 부채·자본 0~1 레벨, 3800 은 남김)
		for (int i = rows.size() - 1; i >= 0; i--) {
			Row x = rows.get(i);
			if (x.ndramt == null || x.ncramt == null || x.bdramt == null || x.bcramt == null) continue;   // PB: null = 0 은 거짓
			String cd = x.acccd == null ? "" : x.acccd;
			Integer lv = x.acclv;
			if (lv != null && (lv == 0 || lv == 1 || lv == 2) && cd.startsWith("1")) continue;
			if (lv != null && (lv == 0 || lv == 1) && (cd.startsWith("2") || cd.startsWith("3"))) continue;
			if ("3800".equals(cd)) continue;
			if (x.ndramt == 0 && x.ncramt == 0 && x.bdramt == 0 && x.bcramt == 0) rows.remove(i);
		}

		List<Map<String, Object>> list = new ArrayList<>();
		rows.forEach(r -> list.add(r.toMap()));
		out.put("rows", list);
		return out;
	}

	/** dw_1 RetrieveEnd */
	private void retrieveEnd(List<Row> rows) {
		// 1) 집계 안 하는 계정 0 · 대분류가 다른 차감계정 (예: 퇴직급여충당부채 ↔ 퇴직연금운용자산)
		for (int i = rows.size() - 1; i >= 0; i--) {
			Row r = rows.get(i);
			if (!"1".equals(r.spyn)) { r.ndramt = 0L; r.ncramt = 0L; r.bdramt = 0L; r.bcramt = 0L; }
			String cac = r.cacccd;
			if (cac == null || cac.isEmpty() || r.acccd.isEmpty() || r.acccd.charAt(0) == cac.charAt(0)) continue;
			int f = find(rows, cac);
			if (f < 0) continue;
			Row c = rows.get(f);
			long nc = z(r.ncramt), bc = z(r.bcramt), snc = z(c.ncramt), sbc = z(c.bcramt);

			c.ncramt = nc - snc < 0 ? snc - nc : 0L;
			c.bcramt = bc - sbc < 0 ? sbc - bc : 0L;

			Row n = new Row();
			n.acccd = r.acccd; n.formnm = c.formnm; n.cacccd = ""; n.kind = "sub";
			if (nc - snc < 0) { r.ncramt = 0L; r.ndramt = nc; n.ndramt = nc; n.ncramt = 0L; }
			else { r.ncramt = nc - snc; r.ndramt = nc; n.ndramt = snc; n.ncramt = 0L; }
			if (bc - sbc < 0) { r.bcramt = 0L; r.bdramt = bc; n.bdramt = bc; n.bcramt = 0L; }
			else { r.bcramt = bc - sbc; r.bdramt = bc; n.bdramt = sbc; n.bcramt = 0L; }
			rows.add(i + 1, n);   // 원계정 바로 아래
		}
		sortByAcccd(rows);

		// 2) 같은 대분류의 차감계정 (예: 감가상각누계액). 한 계정에 차감계정이 여럿이면 누적해서 뺀다
		String tem = "", pre = "";
		int cnt = 0;
		long sumN = 0, sumB = 0;
		for (int i = 0; i < rows.size(); i++) {
			Row r = rows.get(i);
			String cac = r.cacccd;
			if (cac == null || cac.isEmpty()) continue;
			if (z(r.ncramt) == 0 && z(r.ndramt) == 0 && z(r.bcramt) == 0 && z(r.bdramt) == 0) continue;
			int f = find(rows, cac);
			if (f < 0) continue;
			if (!tem.equals(cac)) { sumN = 0; sumB = 0; cnt = 0; }
			Row c = rows.get(f);
			long namt = z(r.ncramt), bamt = z(r.bcramt);
			long ntamt = z(c.ncramt), btamt = z(c.bcramt);
			if (ntamt > 0) sumN = ntamt;
			if (btamt > 0) sumB = btamt;
			if (z(c.ndramt) > 0) ntamt = z(c.ndramt);   // 두 번째 차감부터는 옮겨 둔 원계정 금액
			if (z(c.bdramt) > 0) btamt = z(c.bdramt);

			if (r.acccd.charAt(0) == cac.charAt(0)) {
				sumN -= namt; sumB -= bamt;
				c.ndramt = ntamt; c.ncramt = 0L; c.bdramt = btamt; c.bcramt = 0L;
				r.ndramt = namt; r.ncramt = sumN; r.bdramt = bamt; r.bcramt = sumB;
				if (cnt > 0) {
					int pf = find(rows, pre);
					if (pf >= 0) { rows.get(pf).ncramt = 0L; rows.get(pf).bcramt = 0L; }
				}
			}
			tem = cac; cnt++;
			pre = r.acccd;
		}

		// 3) 상위계정 합계 : 집계 계정(spyn=1)의 잔액을 상위로 레벨 0 까지 더한다
		for (Row r : rows) {
			if (!"1".equals(r.spyn)) continue;
			long nc = z(r.ncramt), bc = z(r.bcramt);
			String u = r.uacccd;
			int lv = r.acclv == null ? 0 : r.acclv;
			for (int h = lv; h >= 0; h--) {
				int f = find(rows, u);
				if (f < 0 || u == null || u.isEmpty()) break;
				Row up = rows.get(f);
				up.ncramt = z(up.ncramt) + nc;
				up.bcramt = z(up.bcramt) + bc;
				u = up.uacccd;
			}
		}
	}

	/** wf_incom : 당기순이익 */
	private void incom(List<Row> rows, String custcd, String spjangcd, String ntodate, String btodate) {
		long a4 = 0, p4 = 0;
		int f1 = find(rows, "3810");
		if (f1 >= 0) { a4 = z(rows.get(f1).ncramt); p4 = z(rows.get(f1).bcramt); }
		int f4 = find(rows, "3998"), f5 = find(rows, "3999"), f10 = find(rows, "1999");
		long a5 = f4 >= 0 ? z(rows.get(f4).ncramt) : 0, p5 = f4 >= 0 ? z(rows.get(f4).bcramt) : 0;
		long a6 = f5 >= 0 ? z(rows.get(f5).ncramt) : 0, p6 = f5 >= 0 ? z(rows.get(f5).bcramt) : 0;
		long a10 = f10 >= 0 ? z(rows.get(f10).ncramt) : 0, p10 = f10 >= 0 ? z(rows.get(f10).bcramt) : 0;

		long inc = a10 - a6, pinc = p10 - p6;   // 당기 · 전기 당기순이익

		if (f1 >= 0) { rows.get(f1).ncramt = a4 + inc; rows.get(f1).bcramt = p4 + pinc; }
		if (f4 >= 0) { rows.get(f4).ncramt = a5 + inc; rows.get(f4).bcramt = p5 + pinc; }
		if (f5 >= 0) { rows.get(f5).ncramt = a6 + inc; rows.get(f5).bcramt = p6 + pinc; }

		// 미처분이익잉여금 상위계정에도 반영 (최대 4단계)
		String u = f1 >= 0 ? rows.get(f1).uacccd : "";
		for (int i = 0; i < 4; i++) {
			int f = find(rows, u);
			if (f < 0) break;
			Row up = rows.get(f);
			up.ncramt = z(up.ncramt) + inc;
			up.bcramt = z(up.bcramt) + pinc;
			u = up.uacccd;
			if (up.acclv != null && up.acclv == 0) break;
			if (u == null || u.isEmpty()) break;
		}

		if (f1 < 0) f1 = find(rows, "3800");
		// 3810(또는 3800) 다음의 38xx 줄
		for (int i = f1 + 1; i < rows.size(); i++) {
			String cd = rows.get(i).acccd;
			if (cd != null && cd.startsWith("38")) { f1 = i; break; }
		}

		MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd);
		if (inc == 0) {
			Map<String, Object> r = sqlRunner.getRow("SELECT cramt FROM tb_ab002 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = '3810' AND yymm = :ym",
				p.addValue("ym", ntodate.substring(0, 4) + "12"));
			inc = r == null ? 0 : z(num(r.get("cramt")));
		}
		if (pinc == 0) {
			Map<String, Object> r = sqlRunner.getRow("SELECT cramt FROM tb_ab002 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = '3810' AND yymm = :ym",
				p.addValue("ym", btodate.substring(0, 4) + "12"));
			pinc = r == null ? 0 : z(num(r.get("cramt")));
		}

		int fk = find(rows, "9500");
		if (fk >= 0 && "S_KBC".equals(custcd)) {   // 볼링 요청
			inc += z(rows.get(fk).ncramt);
			rows.remove(fk);
			if (fk < f1) f1--;
		}

		String bal = balflag(custcd, spjangcd);
		DecimalFormat df = new DecimalFormat("#,##0");
		List<Row> add = new ArrayList<>();
		add.add(textRow("    " + (inc < 0 ? "[ 당   기   순  손  실 ]" : "[ 당   기   순  이  익 ]")));
		if ("1".equals(bal)) add.add(textRow("    당기: "));
		else {
			add.add(textRow("    당기 (" + df.format(inc) + ")"));
			add.add(textRow("    전기 (" + df.format(pinc) + ")"));
		}
		rows.addAll(Math.max(0, f1 + 1), add);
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

	private static Row textRow(String t) { Row r = new Row(); r.formnm = t; r.kind = "inc"; return r; }

	private String balflag(String custcd, String spjangcd) {
		try {
			Map<String, Object> r = sqlRunner.getRow("SELECT balflag FROM tb_xenv WHERE custcd = :custcd AND spjangcd = :spjangcd",
				new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd));
			String v = r == null ? "" : s(r.get("balflag"));
			return v.isEmpty() ? "0" : v;
		} catch (Exception e) {   // 컬럼이 없는 DB (PB 는 화면을 열 때 ALTER TABLE 로 만들었다)
			return "0";
		}
	}

	/** 원본 d_book20 */
	private static final String SQL = """
		SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		       CAST(0 AS numeric(12,0)) AS ndramt,
		       CAST(0 AS numeric(12,0)) AS bdramt,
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
		      FROM TB_AC001 A
		     WHERE A.custcd = :custcd AND A.dcpl = '1' AND A.acccd NOT IN ('2999', '3998', '3999')
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0)), 0, 0
		      FROM TB_AC001 A, TB_AA010 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND A.acccd NOT IN ('3998', '3999')
		       AND B.spdate BETWEEN LEFT(:nfrdate,4) + '0101' AND :ntodate
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		    UNION ALL
		    SELECT A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd,
		           0, 0, SUM(ISNULL(B.dramt,0)), SUM(ISNULL(B.cramt,0))
		      FROM TB_AC001 A, TB_AB002 B
		     WHERE A.custcd = B.custcd AND A.acccd = B.acccd AND B.custcd = :custcd AND B.spjangcd = :spjangcd
		       AND A.dcpl = '1' AND B.yymm = LEFT(:nfrdate,4) + '00' AND A.acccd NOT IN ('3998', '3999')
		     GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		  ) A
		 GROUP BY A.acccd, A.acclv, A.drcr, A.spyn, A.cacccd, A.formnm, A.uacccd
		""";
}
