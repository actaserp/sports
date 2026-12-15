package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 이익잉여금처분계산서 (원본 w_geolsan005 / d_geolsan005_n01 · d_geolsan005_ncondi)
 *  조회 : 기수(term)로 TB_AC100 을 읽는다. 없으면 ue_new 처럼 17줄 양식을 새로 만든다.
 *   - 각 계정 금액 (wf_acccd) : 그 해 전표(tb_aa010) 대변 합 − 차변 합
 *   - 당기순이익 (wf_plus)    : d_book21 로 손익 계산 (판관비 i7000 · 8700 은 8500 부호에 따라 8510 가감)
 *   - 이월이익잉여금           : TB_AB001 3800 (연도0000) 대변 − 차변
 *   - Ⅰ · Ⅳ 합계(cramt)       = 당기순이익 + 이월이익잉여금 − |3810 + 3830 + 3840 + 3850|   (원본 그대로)
 *   - Ⅰ 줄 금액(dramt)         = 당기순이익 (원본 wf_iptermdata 가 덮어씀)
 *   - 전기 칸 (wf_iptermdata)   : 전기 기수 TB_AC100 의 dramt · cramt 를 줄 순서대로
 *  저장 : 업체 + 사업장 + 기수 + seq + 계정으로 찾아 고치고, 없으면 넣는다 (지우지 않음).
 *  원본과 다른 점 : 기수 · 매출액 계정 조회에 업체 조건을 넣었다 (원본은 업체 조건이 없음).
 */
@Slf4j
@Service
public class RetainedEarningsService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return new java.math.BigDecimal(String.valueOf(o).trim()).longValue(); } catch (Exception e) { return 0; }
	}
	private Map<String, Object> first(String sql, MapSqlParameterSource p) {
		List<Map<String, Object>> l = sqlRunner.getRows(sql, p);
		return l.isEmpty() ? null : l.get(0);
	}

	private String[] biz() {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = first("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s", new MapSqlParameterSource("s", spjangcd));
		return new String[]{spjangcd, b == null ? "" : s(b.get("custcd")), b == null ? "" : s(b.get("spjangnm"))};
	}

	/** 기수 목록 (원본 dddw_tb_ac020_n01) + 기본 기수 (원본 constructor : 올해 1/1 로 시작하는 기수) */
	public Map<String, Object> terms() {
		String[] bz = biz();
		MapSqlParameterSource p = new MapSqlParameterSource("c", bz[1]);
		List<Map<String, Object>> list = sqlRunner.getRows(
			"SELECT LTRIM(RTRIM(CAST(term AS varchar(10)))) AS term, frdate, todate FROM TB_AC020 WHERE custcd = :c ORDER BY frdate DESC", p);
		String y = String.valueOf(LocalDate.now().getYear());
		String def = "";
		for (Map<String, Object> r : list) if ((y + "0101").equals(s(r.get("frdate")))) { def = s(r.get("term")); break; }
		if (def.isEmpty() && !list.isEmpty()) def = s(list.get(0).get("term"));
		Map<String, Object> out = new HashMap<>();
		out.put("list", list); out.put("term", def);
		return out;
	}

	public Map<String, Object> read(String termIn, boolean renew) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1];
		String term = s(termIn);
		if (term.isEmpty()) throw new IllegalArgumentException("기수를 선택하세요.");
		MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("term", term);

		// 원본 term ItemChanged : 기수 → 당기 기간, 전기 = 작년 1/1 ~ 12/31 과 그 기수
		Map<String, Object> t = first("SELECT frdate, todate FROM TB_AC020 WHERE custcd = :custcd AND LTRIM(RTRIM(CAST(term AS varchar(10)))) = :term", p);
		if (t == null) throw new IllegalArgumentException("기수를 다시 선택하세요.");
		String frdate = digits(s(t.get("frdate"))), todate = digits(s(t.get("todate")));
		if (frdate.length() != 8) throw new IllegalArgumentException("기수 기간이 올바르지 않습니다.");
		String year = frdate.substring(0, 4), pyear = String.valueOf(Integer.parseInt(year) - 1);
		Map<String, Object> pt = first("SELECT LTRIM(RTRIM(CAST(term AS varchar(10)))) AS term FROM TB_AC020 WHERE custcd = :custcd AND frdate = :f",
			new MapSqlParameterSource().addValue("custcd", custcd).addValue("f", pyear + "0101"));
		String pterm = pt == null ? "" : s(pt.get("term"));

		List<Map<String, Object>> rows = renew ? new ArrayList<>() : load(custcd, spjangcd, term);
		boolean saved = !rows.isEmpty();
		String stoday = saved ? digits(s(rows.get(0).get("spdate"))) : year + "1231";
		if (!saved) rows = build(custcd, spjangcd, frdate, todate, pyear);

		// 원본 dw_1 RetrieveEnd → wf_iptermdata (저장된 자료를 불러와도 매번) :
		//  전기 칸 = 전기 기수 TB_AC100 의 dramt · cramt 를 줄 순서대로 (없으면 0)
		//  첫 3810 줄 금액 = wf_incom 당기순이익
		String ptoday = "";
		List<Map<String, Object>> prev = pterm.isEmpty() ? List.of() : load(custcd, spjangcd, pterm);
		if (!prev.isEmpty()) ptoday = digits(s(prev.get(0).get("spdate")));
		for (int i = 0; i < rows.size(); i++) {
			rows.get(i).put("pdramt", i < prev.size() ? n(prev.get(i).get("dramt")) : 0L);
			rows.get(i).put("pcramt", i < prev.size() ? n(prev.get(i).get("cramt")) : 0L);
		}
		for (Map<String, Object> r : rows) {
			if ("3810".equals(s(r.get("acccd")))) { r.put("dramt", incom(custcd, spjangcd, year, pyear)); break; }
		}

		Map<String, Object> out = new HashMap<>();
		out.put("spjangnm", bz[2]);
		out.put("term", term); out.put("frdate", frdate); out.put("todate", todate);
		out.put("pterm", pterm); out.put("pfrdate", pyear + "0101"); out.put("ptodate", pyear + "1231");
		out.put("stoday", stoday); out.put("ptoday", ptoday);
		out.put("saved", saved);
		out.put("rows", rows);
		return out;
	}

	/** 원본 d_geolsan005_n01 (Sort : seq) */
	private List<Map<String, Object>> load(String custcd, String spjangcd, String term) {
		List<Map<String, Object>> l = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows("""
			SELECT custcd, spjangcd, spyear, spdate, acccd, seq, term, accnm, formnm, dramt, cramt, pdramt, pcramt
			  FROM TB_AC100
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LTRIM(RTRIM(term)) = :term
			 ORDER BY seq, CASE WHEN LTRIM(RTRIM(ISNULL(acccd, ''))) = '' THEN 0 ELSE 1 END, acccd
			""", new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("term", term))) {
			Map<String, Object> m = new LinkedHashMap<>(r);
			m.put("acccd", s(r.get("acccd"))); m.put("formnm", r.get("formnm") == null ? "" : String.valueOf(r.get("formnm")));
			m.put("dramt", n(r.get("dramt"))); m.put("cramt", n(r.get("cramt")));
			m.put("pdramt", n(r.get("pdramt"))); m.put("pcramt", n(r.get("pcramt")));
			l.add(m);
		}
		return l;
	}

	/** 원본 ue_new : 17줄 양식 */
	private List<Map<String, Object>> build(String custcd, String spjangcd, String frdate, String todate, String pyear) {
		String year = frdate.substring(0, 4);
		List<Map<String, Object>> rows = new ArrayList<>();
		long sum = 0;
		long a;
		a = add(rows, custcd, spjangcd, year, "3810", "Ⅰ. ", null, 1, true);  sum += a;   // 미처리결손금
		add(rows, custcd, spjangcd, year, "3810", null, "  1. 전기이월이익잉여금", 2, false);
		a = add(rows, custcd, spjangcd, year, "3830", "  2. ", null, 3, true);   sum += a;   // 전기오류수정이익
		a = add(rows, custcd, spjangcd, year, "3840", "  3. ", null, 4, true);   sum += a;   // 전기오류수정손실
		a = add(rows, custcd, spjangcd, year, "3850", "  4. ", null, 5, true);   sum += a;   // 중간배당금
		add(rows, custcd, spjangcd, year, "9500", "  5. ", null, 6, false);                  // 당기순이익
		blank(rows, "", "Ⅱ. 결손금 처리액", 7);
		add(rows, custcd, spjangcd, year, "3700", "  1. ", null, 7, true);   // 임의적립금
		add(rows, custcd, spjangcd, year, "3620", "  2. ", null, 8, true);   // 이익준비금
		add(rows, custcd, spjangcd, year, "3630", "  3. ", null, 9, true);   // 기업합리화적립금
		blank(rows, "", "Ⅲ. 이익잉여금처분액", 10);
		add(rows, custcd, spjangcd, year, "3620", "  1. ", null, 11, true);
		add(rows, custcd, spjangcd, year, "3630", "  2. ", null, 12, true);
		add(rows, custcd, spjangcd, year, "3710", "  3. ", null, 13, true);  // 사업확장적립금
		add(rows, custcd, spjangcd, year, "3715", "  4. ", null, 14, true);  // 감채적립금
		add(rows, custcd, spjangcd, year, "3720", "  5. ", null, 15, true);  // 배당평균적립금
		blank(rows, "0000", "Ⅳ. 차기이월미처리결손금", 16);

		MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd);
		// 이월이익잉여금 : TB_AB001 3800 (연도0000) 대변 − 차변
		Map<String, Object> sv = first("SELECT SUM(cramt) AS cramt, SUM(dramt) AS dramt FROM TB_AB001 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = '3800' AND yymmdd = :d",
			p.addValue("d", year + "0000"));
		long save = sv == null ? 0 : n(sv.get("cramt")) - n(sv.get("dramt"));
		long income = income(custcd, spjangcd, year + "0000", todate, pyear + "0000", pyear + "1231");

		rows.get(5).put("dramt", income);                 // 9500 당기순이익
		rows.get(1).put("dramt", save);                   // 전기이월이익잉여금
		long tot = income + save - Math.abs(sum);
		rows.get(0).put("cramt", tot);
		rows.get(rows.size() - 1).put("cramt", tot);
		return rows;
	}

	private long add(List<Map<String, Object>> rows, String custcd, String spjangcd, String year, String acccd,
	                 String prefix, String fixedNm, int seq, boolean withAmt) {
		MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("acccd", acccd).addValue("y", year);
		Map<String, Object> ac = first("SELECT accnm, formnm FROM tb_ac001 WHERE custcd = :custcd AND acccd = :acccd", p);
		long amt = 0;
		if (withAmt) {
			Map<String, Object> m = first("SELECT SUM(cramt) - SUM(dramt) AS amt FROM tb_aa010 WHERE custcd = :custcd AND spjangcd = :spjangcd AND acccd = :acccd AND LEFT(spdate, 4) = :y", p);
			amt = m == null ? 0 : n(m.get("amt"));
		}
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("acccd", acccd);
		r.put("accnm", ac == null ? "" : s(ac.get("accnm")));
		r.put("formnm", fixedNm != null ? fixedNm : prefix + (ac == null || ac.get("formnm") == null ? "" : String.valueOf(ac.get("formnm"))));
		r.put("seq", seq);
		r.put("dramt", amt); r.put("cramt", 0L); r.put("pdramt", 0L); r.put("pcramt", 0L);
		rows.add(r);
		return amt;
	}

	private void blank(List<Map<String, Object>> rows, String acccd, String nm, int seq) {
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("acccd", acccd); r.put("accnm", ""); r.put("formnm", nm); r.put("seq", seq);
		r.put("dramt", 0L); r.put("cramt", 0L); r.put("pdramt", 0L); r.put("pcramt", 0L);
		rows.add(r);
	}

	/** 원본 wf_plus : d_book21 로 당기순이익 */
	private long income(String custcd, String spjangcd, String nfrdate, String ntodate, String bfrdate, String btodate) {
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", nfrdate).addValue("ntodate", ntodate)
			.addValue("bfrdate", bfrdate).addValue("btodate", btodate);
		List<Map<String, Object>> rows = sqlRunner.getRows(IncomeTotalService.SQL, p);
		if (rows.isEmpty()) return 0;
		Map<String, Object> sa = first("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND (accnm LIKE '매출액%' OR accnm LIKE '세입수입%') ORDER BY acccd", p);
		String saleCd = sa == null || s(sa.get("acccd")).isEmpty() ? "5010" : s(sa.get("acccd"));
		long[] N = new long[11];
		Map<String, Object> f;
		if ((f = find(rows, saleCd)) != null) N[1] = n(f.get("ncramt"));
		if ((f = find(rows, "5600")) != null) N[2] = n(f.get("ncramt")) - n(f.get("ndramt"));
		N[3] = N[1] - N[2];
		Map<String, Object> i7 = first("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND i7000 = '1'", p);
		String i7000 = i7 == null ? "" : s(i7.get("acccd"));
		if (!i7000.isEmpty() && !"0".equals(i7000) && (f = find(rows, i7000)) != null) N[4] = n(f.get("ncramt")) - n(f.get("ndramt"));
		if ((f = find(rows, "7000")) != null) N[4] += n(f.get("ncramt")) - n(f.get("ndramt"));
		N[5] = N[3] - N[4];
		if ((f = find(rows, "8100")) != null) N[6] = n(f.get("ncramt")) - n(f.get("ndramt"));
		if ((f = find(rows, "8300")) != null) N[7] = n(f.get("ncramt"));
		N[8] = N[5] + N[6] - N[7];
		if ((f = find(rows, "8510")) != null) N[9] = n(f.get("ndramt")) - n(f.get("ncramt"));
		N[10] = N[8] < 0 ? N[8] + N[9] : N[8] - N[9];
		return N[10];
	}

	/** 원본 wf_incom : 첫 3810 줄 금액. wf_plus 와 달리 비용 계정은 차변 + 대변을 빼고, i7000 은 보지 않는다 */
	private long incom(String custcd, String spjangcd, String year, String pyear) {
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", year + "0000").addValue("ntodate", year + "1231")
			.addValue("bfrdate", pyear + "0101").addValue("btodate", pyear + "1231");
		List<Map<String, Object>> rows = sqlRunner.getRows(IncomeTotalService.SQL, p);
		if (rows.isEmpty()) return 0;
		Map<String, Object> sa = first("SELECT TOP 1 acccd FROM tb_ac001 WHERE custcd = :custcd AND (accnm LIKE '매출액%' OR accnm LIKE '세입수입%') ORDER BY acccd", p);
		String saleCd = sa == null || s(sa.get("acccd")).isEmpty() ? "5010" : s(sa.get("acccd"));
		long v = 0;
		Map<String, Object> f;
		if ((f = find(rows, saleCd)) != null) v = n(f.get("ncramt")) - n(f.get("ndramt"));
		for (String cd : new String[]{"5600", "7000", "8300", "8510"})
			if ((f = find(rows, cd)) != null) v -= n(f.get("ndramt")) + n(f.get("ncramt"));
		if ((f = find(rows, "8100")) != null) v += n(f.get("ncramt")) - n(f.get("ndramt"));
		return v;
	}

	private static Map<String, Object> find(List<Map<String, Object>> rows, String cd) {
		for (Map<String, Object> r : rows) if (cd.equals(s(r.get("acccd")))) return r;
		return null;
	}

	/** 저장 (원본 ue_save : dw_1.Update). spyear · spdate 는 처분확정일로 (원본 stoday ItemChanged) */
	@Transactional
	public void save(Map<String, Object> body) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1];
		String term = s(body.get("term"));
		String spdate = digits(s(body.get("stoday")));
		if (term.isEmpty()) throw new IllegalArgumentException("기수를 선택하세요.");
		if (spdate.length() != 8) throw new IllegalArgumentException("처분확정일을 입력하세요.");
		Object ro = body.get("rows");
		if (!(ro instanceof List) || ((List<?>) ro).isEmpty()) throw new IllegalArgumentException("저장할 자료가 없습니다.");
		for (Object o : (List<?>) ro) {
			if (!(o instanceof Map)) continue;
			Map<?, ?> r = (Map<?, ?>) o;
			MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("term", term)
				.addValue("spyear", spdate.substring(0, 4)).addValue("spdate", spdate)
				.addValue("acccd", s(r.get("acccd"))).addValue("seq", (int) n(r.get("seq")))
				.addValue("accnm", s(r.get("accnm"))).addValue("formnm", r.get("formnm") == null ? "" : String.valueOf(r.get("formnm")))
				.addValue("dramt", n(r.get("dramt"))).addValue("cramt", n(r.get("cramt")))
				.addValue("pdramt", n(r.get("pdramt"))).addValue("pcramt", n(r.get("pcramt")));
			int u = sqlRunner.execute("""
				UPDATE TB_AC100 SET spyear = :spyear, spdate = :spdate, accnm = :accnm, formnm = :formnm,
				       dramt = :dramt, cramt = :cramt, pdramt = :pdramt, pcramt = :pcramt
				 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LTRIM(RTRIM(term)) = :term AND seq = :seq AND acccd = :acccd
				""", p);
			if (u == 0) sqlRunner.execute("""
				INSERT INTO TB_AC100 (custcd, spjangcd, spyear, spdate, acccd, seq, term, accnm, formnm, dramt, cramt, pdramt, pcramt)
				VALUES (:custcd, :spjangcd, :spyear, :spdate, :acccd, :seq, :term, :accnm, :formnm, :dramt, :cramt, :pdramt, :pcramt)
				""", p);
		}
	}

	/* ================================================================
	 * 결산 전표처리 팝업 (원본 w_geolsan005_npop / d_geolsan005_pop_n01 · TB_AB008)
	 * ================================================================ */

	private Map<String, Object> termInfo(String custcd, String term) {
		Map<String, Object> t = first("SELECT frdate, todate FROM TB_AC020 WHERE custcd = :c AND LTRIM(RTRIM(CAST(term AS varchar(10)))) = :t",
			new MapSqlParameterSource().addValue("c", custcd).addValue("t", s(term)));
		if (t == null) throw new IllegalArgumentException("기수를 다시 선택하세요.");
		String fr = digits(s(t.get("frdate"))), to = digits(s(t.get("todate")));
		if (fr.length() != 8 || to.length() != 8) throw new IllegalArgumentException("기수 기간이 올바르지 않습니다.");
		Map<String, Object> m = new HashMap<>();
		m.put("frdate", fr); m.put("todate", to); m.put("yyyymm", fr.substring(0, 6));
		m.put("pyear", String.valueOf(Integer.parseInt(fr.substring(0, 4)) - 1));
		return m;
	}

	private List<Map<String, Object>> loadClosing(String custcd, String spjangcd, String yyyymm) {
		List<Map<String, Object>> l = new ArrayList<>();
		for (Map<String, Object> r : sqlRunner.getRows("""
			SELECT repcd, seq, cdnm, lacccd, laccnm, dramt, cramt, spdate, spnum, spseq
			  FROM TB_AB008
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm
			 ORDER BY repcd, CASE WHEN ISNUMERIC(seq) = 1 THEN CAST(seq AS int) ELSE 9999 END, seq
			""", new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("yyyymm", yyyymm))) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("repcd", s(r.get("repcd"))); m.put("seq", s(r.get("seq"))); m.put("cdnm", s(r.get("cdnm")));
			m.put("lacccd", s(r.get("lacccd"))); m.put("laccnm", s(r.get("laccnm")));
			m.put("dramt", n(r.get("dramt"))); m.put("cramt", n(r.get("cramt")));
			m.put("spdate", s(r.get("spdate"))); m.put("spnum", s(r.get("spnum"))); m.put("spseq", s(r.get("spseq")));
			l.add(m);
		}
		return l;
	}

	/** 원본 open : TB_AB008 조회, 없으면 wf_newrtn */
	public Map<String, Object> closingRead(String term, boolean renew) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1];
		Map<String, Object> t = termInfo(custcd, term);
		String yyyymm = (String) t.get("yyyymm");
		List<Map<String, Object>> rows = loadClosing(custcd, spjangcd, yyyymm);
		boolean saved = !rows.isEmpty();
		if (renew) { saved = false; }   // 미리보기 : 저장된 내역 대신 지금 전표로 다시 계산 (DB 는 그대로)
		if (!saved) rows = newrtn(custcd, spjangcd, (String) t.get("frdate"), (String) t.get("todate"), (String) t.get("pyear"));
		boolean slip = false;
		if (renew) out0: for (Map<String, Object> r : loadClosing(custcd, spjangcd, yyyymm)) if (!s(r.get("spdate")).isEmpty()) { slip = true; break out0; }
		if (!renew) for (Map<String, Object> r : rows) if (!s(r.get("spdate")).isEmpty()) { slip = true; break; }
		Map<String, Object> out = new HashMap<>();
		out.put("yyyymm", yyyymm); out.put("saved", saved); out.put("slip", slip); out.put("rows", rows);
		return out;
	}

	/** 원본 wf_newrtn : 손익 대체 내역 (01 수입 → 손익, 02 손익 → 비용, 04 손익 → 당기순이익, 05 당기순이익 → 3810) */
	private List<Map<String, Object>> newrtn(String custcd, String spjangcd, String frdate, String todate, String pyear) {
		String year = frdate.substring(0, 4);
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("nfrdate", year + "0000").addValue("ntodate", todate)
			.addValue("bfrdate", pyear + "0000").addValue("btodate", pyear + "1231");
		List<Map<String, Object>> pl = sqlRunner.getRows(IncomeTotalService.SQL, p);   // 원본 dw_3 (d_book21), 계정코드 순
		List<Map<String, Object>> out = new ArrayList<>();
		int[] cnt = {0};
		long s1 = 0, s2 = 0;
		for (Map<String, Object> r : pl) {
			String cd = s(r.get("acccd")), l2 = cd.length() >= 2 ? cd.substring(0, 2) : cd;
			if (!"1".equals(s(r.get("spyn")))) continue;
			if (cd.startsWith("5") || (l2.compareTo("81") >= 0 && l2.compareTo("82") <= 0)) {
				long a = n(r.get("ndramt")); s1 += a;
				out.add(line(custcd, "01", cnt[0]++, "손익계정에 대체", cd, a, 0));
			}
		}
		cnt[0]++;
		out.add(line(custcd, "01", cnt[0]++, "손익계정에 대체", "5000", 0, s1));
		for (Map<String, Object> r : pl) {
			String cd = s(r.get("acccd")), l2 = cd.length() >= 2 ? cd.substring(0, 2) : cd;
			if (!"1".equals(s(r.get("spyn")))) continue;
			if (cd.startsWith("7") || (l2.compareTo("83") >= 0 && l2.compareTo("85") <= 0)) {
				long a = n(r.get("ndramt")); s2 += a;
				out.add(line(custcd, "02", cnt[0]++, "비용에서 대체", cd, 0, a));
			}
		}
		cnt[0]++;
		out.add(line(custcd, "02", cnt[0]++, "비용에서 대체", "5000", s2, 0));
		long s3 = s1 - s2;
		String nm = s3 > 0 ? "당기손순익 잉여금대체" : "당기손순익 결손금대체";
		out.add(line(custcd, "04", cnt[0]++, nm, "5000", s3, 0));
		out.add(line(custcd, "04", cnt[0]++, nm, "9500", 0, s3));
		out.add(line(custcd, "05", cnt[0]++, "이월결손금에서 대체", "9500", s3, 0));
		out.add(line(custcd, "05", cnt[0], "이월결손금에서 대체", "3810", 0, s3));
		return out;
	}

	private Map<String, Object> line(String custcd, String repcd, int seq, String cdnm, String acccd, long dr, long cr) {
		Map<String, Object> ac = first("SELECT accnm FROM tb_ac001 WHERE custcd = :c AND acccd = :a",
			new MapSqlParameterSource().addValue("c", custcd).addValue("a", acccd));
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("repcd", repcd); m.put("seq", String.valueOf(seq)); m.put("cdnm", cdnm);
		m.put("lacccd", acccd); m.put("laccnm", ac == null ? "" : s(ac.get("accnm")));
		m.put("dramt", dr); m.put("cramt", cr);
		m.put("spdate", ""); m.put("spnum", ""); m.put("spseq", "");
		return m;
	}

	/** 원본 ue_save (dw_1.Update) : 같은 연월 · repcd · seq 줄은 고치고, 없으면 넣는다 */
	private void saveClosing(String custcd, String spjangcd, String yyyymm, List<?> rows) {
		for (Object o : rows) {
			if (!(o instanceof Map)) continue;
			Map<?, ?> r = (Map<?, ?>) o;
			MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("yyyymm", yyyymm)
				.addValue("repcd", s(r.get("repcd"))).addValue("seq", s(r.get("seq"))).addValue("cdnm", s(r.get("cdnm")))
				.addValue("lacccd", s(r.get("lacccd"))).addValue("laccnm", s(r.get("laccnm")))
				.addValue("dramt", n(r.get("dramt"))).addValue("cramt", n(r.get("cramt")))
				.addValue("spdate", s(r.get("spdate"))).addValue("spnum", s(r.get("spnum"))).addValue("spseq", s(r.get("spseq")));
			int u = sqlRunner.execute("""
				UPDATE TB_AB008 SET cdnm = :cdnm, lacccd = :lacccd, laccnm = :laccnm, dramt = :dramt, cramt = :cramt,
				       spdate = :spdate, spnum = :spnum, spseq = :spseq
				 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm AND repcd = :repcd AND seq = :seq
				""", p);
			if (u == 0) sqlRunner.execute("""
				INSERT INTO TB_AB008 (custcd, spjangcd, bumuncd, yyyymm, budcd, repcd, seq, cdnm, lacccd, laccnm, dramt, cramt, spdate, spnum, spseq)
				VALUES (:custcd, :spjangcd, 'AA', :yyyymm, 'AA', :repcd, :seq, :cdnm, :lacccd, :laccnm, :dramt, :cramt, :spdate, :spnum, :spseq)
				""", p);
		}
	}

	@Transactional
	public void closingSave(Map<String, Object> body) {
		String[] bz = biz();
		Map<String, Object> t = termInfo(bz[1], s(body.get("term")));
		Object ro = body.get("rows");
		if (!(ro instanceof List) || ((List<?>) ro).isEmpty()) throw new IllegalArgumentException("저장할 자료가 없습니다.");
		Map<String, Object> c = first("SELECT COUNT(*) AS cnt FROM TB_AB008 WHERE custcd = :c AND spjangcd = :s AND yyyymm = :y AND LTRIM(RTRIM(ISNULL(spdate, ''))) <> ''",
			new MapSqlParameterSource().addValue("c", bz[1]).addValue("s", bz[0]).addValue("y", t.get("yyyymm")));
		if (c != null && n(c.get("cnt")) > 0) throw new IllegalStateException("전표처리된 내역은 고칠 수 없습니다. 전표취소 후 저장하세요.");
		saveClosing(bz[1], bz[0], (String) t.get("yyyymm"), (List<?>) ro);
	}

	/** 원본 ue_delete : 처분 내역(TB_AB008)만 지운다. 전표가 있으면 먼저 전표취소 */
	@Transactional
	public void closingDelete(Map<String, Object> body) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1];
		String yyyymm = (String) termInfo(custcd, s(body.get("term"))).get("yyyymm");
		MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("yyyymm", yyyymm);
		Map<String, Object> c = first("SELECT COUNT(*) AS cnt FROM TB_AB008 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm AND LTRIM(RTRIM(ISNULL(spdate, ''))) <> ''", p);
		if (c != null && n(c.get("cnt")) > 0) throw new IllegalStateException("전표 취소후 삭제해주세요.");
		sqlRunner.execute("DELETE FROM TB_AB008 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm", p);
	}

	private void checkClose(String custcd, String spjangcd, String spdate) {
		Map<String, Object> r = first("SELECT COUNT(endyn) AS cnt FROM tb_aa050 WHERE yyyymm = LEFT(:d, 6) AND endyn = 'Y' AND custcd = :c AND spjangcd = :s",
			new MapSqlParameterSource().addValue("d", spdate).addValue("c", custcd).addValue("s", spjangcd));
		if (r != null && n(r.get("cnt")) > 0) throw new IllegalStateException(dot(spdate) + " 은 마감된 월입니다. 이월취소 후 처리하세요.");
	}
	private static String dot(String d) { return d.length() == 8 ? d.substring(0, 4) + "." + d.substring(4, 6) + "." + d.substring(6) : d; }

	/**
	 * 원본 cb_3 → wf_insert : repcd 마다 대체 전표 1장 (tiosec 3 · busipur 1 · spoccu AA · setnum 연도+Z)
	 *  3810 줄은 bumuncd AA · iwolflag 2, 나머지는 ZZ · 1. 금액이 0 인 줄은 넣지 않는다.
	 *  원본과 다른 점 : TB_AA011 정리 DELETE 는 하지 않음 · 전표마다 새 번호 · 오류면 전체 되돌림
	 */
	@Transactional
	public Map<String, Object> closingSlip(Map<String, Object> body) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1], spjangnm = bz[2];
		String yyyymm = (String) termInfo(custcd, s(body.get("term"))).get("yyyymm");
		String spdate = digits(s(body.get("procdate")));
		if (spdate.length() != 8) throw new IllegalArgumentException("처리확정일자를 입력하세요.");
		Object ro = body.get("rows");
		if (!(ro instanceof List) || ((List<?>) ro).isEmpty()) throw new IllegalArgumentException("전표처리할 자료가 없습니다.");
		checkClose(custcd, spjangcd, spdate);
		MapSqlParameterSource k = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("yyyymm", yyyymm);
		Map<String, Object> c = first("SELECT COUNT(*) AS cnt FROM TB_AB008 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm AND LTRIM(RTRIM(ISNULL(spdate, ''))) <> ''", k);
		if (c != null && n(c.get("cnt")) > 0) throw new IllegalStateException("이미 전표처리된 자료입니다. 전표취소 후 다시 처리하세요.");

		List<Map<String, Object>> rows = new ArrayList<>();
		for (Object o : (List<?>) ro) if (o instanceof Map) { Map<String, Object> m = new LinkedHashMap<>(); ((Map<?, ?>) o).forEach((a, b) -> m.put(String.valueOf(a), b)); rows.add(m); }
		for (Map<String, Object> r : rows) if (s(r.get("lacccd")).isEmpty()) throw new IllegalArgumentException("계정코드를 등록하세요.");

		String prev = null, spnum = "", first = "";
		int rowseq = 0, made = 0;
		java.sql.Timestamp inputdate = java.sql.Timestamp.valueOf(LocalDate.parse(spdate, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay());
		for (Map<String, Object> r : rows) {
			r.put("spdate", ""); r.put("spnum", ""); r.put("spseq", "");
			long dr = n(r.get("dramt")), cr = n(r.get("cramt"));
			if (dr == 0 && cr == 0) continue;
			String repcd = s(r.get("repcd")), acccd = s(r.get("lacccd")), summy = s(r.get("cdnm"));
			MapSqlParameterSource p = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd)
				.addValue("spdate", spdate).addValue("spjangnm", spjangnm).addValue("summy", summy);
			if (!repcd.equals(prev)) {   // 헤더
				Map<String, Object> nx = first("""
					SELECT ISNULL(MAX(CAST(spnum AS INT)), 0) + 1 AS nx FROM TB_AA009 WITH (UPDLOCK, HOLDLOCK)
					 WHERE custcd = :custcd AND spjangcd = :spjangcd AND LEN(spnum) = 4 AND ISNUMERIC(spnum) = 1 AND LEFT(spdate, 6) = LEFT(:spdate, 6)
					""", p);
				spnum = String.format("%04d", nx == null ? 1 : n(nx.get("nx")));
				if (first.isEmpty()) first = spnum;
				p.addValue("spnum", spnum).addValue("setnum", spdate.substring(0, 4) + "Z");
				sqlRunner.execute("""
					INSERT INTO TB_AA009 (custcd, spjangcd, spdate, spnum, tiosec, cashyn, busipur, spoccu, remark, subject, regdate, spjangnm, setnum)
					VALUES (:custcd, :spjangcd, :spdate, :spnum, '3', '0', '1', 'AA', '', :summy, :spdate, :spjangnm, :setnum)
					""", p);
				rowseq = 1; prev = repcd;
			}
			boolean r3810 = "3810".equals(acccd);
			String spseq = String.format("%04d", rowseq);
			p.addValue("spnum", spnum).addValue("spseq", spseq).addValue("bumuncd", r3810 ? "AA" : "ZZ").addValue("iwolflag", r3810 ? "2" : "1")
				.addValue("acccd", acccd).addValue("accnm", s(r.get("laccnm"))).addValue("drcr", cr != 0 ? "2" : "1")
				.addValue("dramt", dr).addValue("cramt", cr).addValue("inputdate", inputdate).addValue("rowseq", rowseq);
			sqlRunner.execute("""
				INSERT INTO TB_AA010 (custcd, spjangcd, spdate, spnum, spseq, spjangnm, bumuncd, gubun, acccd, accnm,
				                      drcr, dramt, cramt, summy, it1cd, it2cd, tiosec, mssec, spoccu, inputdate, cardnum, rowseq, iwolflag)
				VALUES (:custcd, :spjangcd, :spdate, :spnum, :spseq, :spjangnm, :bumuncd, '2', :acccd, :accnm,
				        :drcr, :dramt, :cramt, :summy, ' ', ' ', '3', '001', 'AA', :inputdate, '', :rowseq, :iwolflag)
				""", p);
			r.put("spdate", spdate); r.put("spnum", spnum); r.put("spseq", spseq);
			rowseq++; made++;
		}
		if (made == 0) throw new IllegalArgumentException("전표처리할 금액이 없습니다.");
		saveClosing(custcd, spjangcd, yyyymm, rows);
		Map<String, Object> out = new HashMap<>();
		out.put("spdate", spdate); out.put("spnum", first);
		return out;
	}

	/** 원본 cb_4 : 전표취소 (TB_AB008 에 적힌 전표를 지우고 전표번호를 비운다). 마감 · 결재 상신 전표는 막는다 */
	@Transactional
	public int closingCancel(Map<String, Object> body) {
		String[] bz = biz();
		String spjangcd = bz[0], custcd = bz[1];
		String yyyymm = (String) termInfo(custcd, s(body.get("term"))).get("yyyymm");
		MapSqlParameterSource k = new MapSqlParameterSource().addValue("custcd", custcd).addValue("spjangcd", spjangcd).addValue("yyyymm", yyyymm);
		List<Map<String, Object>> slips = sqlRunner.getRows("""
			SELECT DISTINCT LTRIM(RTRIM(spdate)) AS spdate, LTRIM(RTRIM(spnum)) AS spnum FROM TB_AB008
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm AND LTRIM(RTRIM(ISNULL(spdate, ''))) <> '' AND LTRIM(RTRIM(ISNULL(spnum, ''))) <> ''
			""", k);
		if (slips.isEmpty()) throw new IllegalStateException("취소할 전표가 없습니다.");
		for (Map<String, Object> sl : slips) {
			String d = s(sl.get("spdate")), no = s(sl.get("spnum"));
			checkClose(custcd, spjangcd, d);
			Map<String, Object> h = first("SELECT appgubun FROM TB_AA009 WHERE custcd = :c AND spjangcd = :s AND spdate = :d AND spnum = :n",
				new MapSqlParameterSource().addValue("c", custcd).addValue("s", spjangcd).addValue("d", d).addValue("n", no));
			String ag = h == null ? "" : s(h.get("appgubun"));
			if (!ag.isEmpty() && !"131".equals(ag)) throw new IllegalStateException(dot(d) + " / " + no + " 전표는 전자결재가 진행 중이라 취소할 수 없습니다.");
		}
		for (Map<String, Object> sl : slips) {
			MapSqlParameterSource p = new MapSqlParameterSource().addValue("c", custcd).addValue("s", spjangcd)
				.addValue("d", s(sl.get("spdate"))).addValue("n", s(sl.get("spnum")));
			sqlRunner.execute("DELETE FROM TB_AA010 WHERE custcd = :c AND spjangcd = :s AND spdate = :d AND spnum = :n", p);
			sqlRunner.execute("DELETE FROM TB_AA009 WHERE custcd = :c AND spjangcd = :s AND spdate = :d AND spnum = :n", p);
		}
		sqlRunner.execute("UPDATE TB_AB008 SET spdate = '', spnum = '', spseq = '' WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm", k);
		return slips.size();
	}
}
