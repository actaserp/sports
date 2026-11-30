package mes.app.payroll.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import javax.transaction.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 기타소득급여등록 (원본 w_j4011 / d_j4011_input · d_j4012_preview2 · d_j4012_preview3 · d_j4011_input_pop_exl2)
 * 일괄입력 팝업   (원본 w_j4011_pop / d_j4011_input_pop)
 * 테이블 TB_J4011  PK (custcd, seq, paybasic, paydate)  — noseq 는 키가 아님 (한 사람 · 귀속월 · 지급일에 한 건)
 */
@Slf4j
@Service
public class EtcIncomePayService {

	private static final String CLAFI = EtcIncomeEarnerService.CLAFI;   // '2' 기타소득

	@Autowired
	SqlRunner sqlRunner;

	private String custcd() {
		Map<String, Object> row = sqlRunner.getRow("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource().addValue("s", TenantContext.get()));
		return row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim();
	}

	private static String str(Map<String, Object> m, String k) {
		Object v = m == null ? null : m.get(k);
		return v == null ? "" : v.toString().trim();
	}

	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }

	private static String likeVal(String v) { return v == null || v.trim().isEmpty() ? "%" : v.trim(); }

	private static BigDecimal dec(Map<String, Object> m, String k) {
		String v = str(m, k).replace(",", "");
		if (v.isEmpty()) return BigDecimal.ZERO;
		try { return new BigDecimal(v); } catch (Exception e) { return BigDecimal.ZERO; }
	}

	private static String nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }

	private MapSqlParameterSource base() {
		return new MapSqlParameterSource().addValue("custcd", custcd()).addValue("clafi", CLAFI)
			.addValue("spjangcd", TenantContext.get());
	}

	// ── 콤보 ─────────────────────────────────────────────

	public Map<String, Object> codes() {
		MapSqlParameterSource p = base();
		Map<String, Object> m = new HashMap<>();
		m.put("spjang", sqlRunner.getRows(
			"SELECT spjangcd AS v, spjangnm AS n FROM tb_xa012 WHERE custcd = :custcd ORDER BY spjangcd", p));
		m.put("divi", sqlRunner.getRows(
			"SELECT spjangcd AS s, divicd AS v, divinm AS n FROM tb_jc002 WHERE custcd = :custcd ORDER BY spjangcd, divicd", p));
		m.put("spjangcd", TenantContext.get());
		return m;
	}

	// ── 메인 : 왼쪽 소득자 목록 (사업소득급여등록과 같은 방식) ─────
	// 원본 ue_retrieve : 귀속월 범위로 조회, 지급액이 있으면 status 1, 계약만료인데 지급이 없으면 뺌, status 내림 · 명칭 순

	public List<Map<String, Object>> list(String ym1, String ym2, String pernm) {
		MapSqlParameterSource p = base().addValue("ym1", digits(ym1)).addValue("ym2", digits(ym2)).addValue("pernm", likeVal(pernm));
		return sqlRunner.getRows("""
			SELECT * FROM (
			  SELECT B.seq, B.comname, B.saupnum, B.rnum, B.forernum, B.foreryn, ISNULL(B.resclafi, '1') AS resclafi,
			         ISNULL(B.conyn, '0') AS conyn,
			         ISNULL((SELECT SUM(A.paysum) FROM TB_J4011 A
			                  WHERE A.custcd = B.custcd AND A.seq = B.seq AND A.paybasic BETWEEN :ym1 AND :ym2), 0) AS paysum
			    FROM TB_J3010 B
			   WHERE B.custcd = :custcd AND B.clafi = :clafi AND B.comname LIKE :pernm + '%'
			) T
			 WHERE NOT (T.conyn = '1' AND T.paysum = 0)
			 ORDER BY CASE WHEN T.paysum > 0 THEN 1 ELSE 0 END DESC, T.comname
			""", p);
	}

	/** 원본 d_j4012_preview3 : 귀속월 합계 (지급액 > 0) */
	public Map<String, Object> totals(String ym1, String ym2) {
		return sqlRunner.getRow("""
			SELECT COUNT(C.seq) AS cnt, ISNULL(SUM(C.paysum), 0) AS paysum, ISNULL(SUM(C.incotax), 0) AS incotax,
			       ISNULL(SUM(C.rtax), 0) AS rtax, ISNULL(SUM(C.nttax), 0) AS nttax, ISNULL(SUM(C.taxdel), 0) AS taxdel
			  FROM TB_J3010 A
			  JOIN TB_J4011 C ON C.custcd = A.custcd AND C.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi
			   AND C.paybasic BETWEEN :ym1 AND :ym2 AND C.paysum > 0
			""", base().addValue("ym1", digits(ym1)).addValue("ym2", digits(ym2)));
	}

	/** 원본 d_j4012_preview2 : 고른 사람의 지급내역, 지급일이 귀속월 시작 ~ 끝달 사이 */
	public List<Map<String, Object>> history(String seq, String ym1, String ym2) {
		return sqlRunner.getRows("""
			SELECT seq, paybasic, paydate, noseq, paysum, usepay, taxrate, incotax, rtax, nttax, taxdel
			  FROM TB_J4011
			 WHERE custcd = :custcd AND seq = :seq AND paydate BETWEEN :fr AND :to
			 ORDER BY paydate, paybasic
			""", base().addValue("seq", seq).addValue("fr", digits(ym1) + "01").addValue("to", digits(ym2) + "99"));
	}

	private static final String ONE = """
		SELECT custcd, seq, paybasic, paydate, noseq, incclafi, incname, holdinteryn, paydetype, taxrate,
		       paysum, usepay, surpay, holdmonth, interate, incotax, rtax, nttax, taxdel, chagamt, remarks,
		       spjangcd, divicd, spdate, spnum, spcheck
		  FROM TB_J4011
		""";

	/** 원본 d_j4011_input */
	public Map<String, Object> one(String seq, String paybasic, String paydate) {
		return sqlRunner.getRow(ONE + " WHERE custcd = :custcd AND seq = :seq AND paybasic = :pb AND paydate = :pd",
			base().addValue("seq", seq).addValue("pb", digits(paybasic)).addValue("pd", digits(paydate)));
	}

	// ── 저장 · 삭제 ───────────────────────────────────────

	private static void checkYm(String v, String name) {
		if (v.length() != 6) throw new IllegalArgumentException(name + "을(를) 입력하십시오.");
		int m = Integer.parseInt(v.substring(4));
		if (m < 1 || m > 12) throw new IllegalArgumentException(name + "이(가) 올바르지 않습니다.");
	}

	private static void checkDate(String v, String name) {
		try { LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE); }
		catch (Exception e) { throw new IllegalArgumentException(name + "을(를) 입력하십시오."); }
	}

	private void deleteKey(String custcd, Map<String, Object> k) {
		sqlRunner.execute("DELETE FROM TB_J4011 WHERE custcd = :custcd AND seq = :seq AND paybasic = :pb AND paydate = :pd",
			new MapSqlParameterSource().addValue("custcd", custcd).addValue("seq", str(k, "seq"))
				.addValue("pb", digits(str(k, "paybasic"))).addValue("pd", digits(str(k, "paydate"))));
	}

	/** 한 건 저장. org 가 있으면 그 키의 행을 고친다 (키가 바뀌면 지우고 새로 넣음) */
	private void saveOne(String custcd, Map<String, Object> r, Map<String, Object> org, String label) {
		String seq = str(r, "seq");
		String pb = digits(str(r, "paybasic")), pd = digits(str(r, "paydate"));
		if (seq.isEmpty()) throw new IllegalArgumentException(label + "기타소득자를 선택하십시오.");
		checkYm(pb, label + "귀속년월");
		checkDate(pd, label + "지급일");
		if (sqlRunner.getRow("SELECT 1 AS x FROM TB_J3010 WHERE custcd = :c AND clafi = :clafi AND seq = :seq",
			new MapSqlParameterSource().addValue("c", custcd).addValue("clafi", CLAFI).addValue("seq", seq)) == null)
			throw new IllegalArgumentException(label + "등록되지 않은 기타소득자입니다.");

		BigDecimal paysum = dec(r, "paysum"), incotax = dec(r, "incotax"), rtax = dec(r, "rtax"),
			nttax = dec(r, "nttax"), taxdel = dec(r, "taxdel");
		// 원본 compute_chagamt : 지급액 - 소득세 - 주민세 - 농특세 - 감면액
		BigDecimal chagamt = paysum.subtract(incotax).subtract(rtax).subtract(nttax).subtract(taxdel);

		boolean sameKey = org != null && seq.equals(str(org, "seq"))
			&& pb.equals(digits(str(org, "paybasic"))) && pd.equals(digits(str(org, "paydate")));
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("seq", seq).addValue("pb", pb).addValue("pd", pd);
		if (!sameKey && sqlRunner.getRow(
			"SELECT 1 AS x FROM TB_J4011 WHERE custcd = :custcd AND seq = :seq AND paybasic = :pb AND paydate = :pd", p) != null)
			throw new IllegalArgumentException(label + "같은 귀속년월 · 지급일의 자료가 이미 있습니다.");

		// 순번 : 비었으면 같은 소득자 · 귀속월 · 지급일의 최대 + 1 (원본 ue_Validation)
		String noseq = str(r, "noseq");
		if (noseq.isEmpty()) {
			Map<String, Object> m = sqlRunner.getRow(
				"SELECT MAX(noseq) AS n FROM TB_J4011 WHERE custcd = :custcd AND spjangcd = :sp AND seq = :seq AND paybasic = :pb AND paydate = :pd",
				new MapSqlParameterSource().addValue("custcd", custcd).addValue("sp", TenantContext.get())
					.addValue("seq", seq).addValue("pb", pb).addValue("pd", pd));
			String max = str(m, "n");
			int n = 1;
			try { if (!max.isEmpty()) n = Integer.parseInt(max) + 1; } catch (NumberFormatException ignore) { n = 1; }
			noseq = String.format("%03d", n);
		}

		p.addValue("noseq", noseq)
			.addValue("incclafi", nullIfEmpty(str(r, "incclafi"))).addValue("incname", nullIfEmpty(str(r, "incname")))
			.addValue("holdinteryn", "1".equals(str(r, "holdinteryn")) ? "1" : "0")
			.addValue("paydetype", nullIfEmpty(str(r, "paydetype")))
			.addValue("taxrate", dec(r, "taxrate")).addValue("paysum", paysum).addValue("usepay", dec(r, "usepay"))
			.addValue("surpay", dec(r, "surpay")).addValue("holdmonth", dec(r, "holdmonth")).addValue("interate", dec(r, "interate"))
			.addValue("incotax", incotax).addValue("rtax", rtax).addValue("nttax", nttax).addValue("taxdel", taxdel)
			.addValue("chagamt", chagamt).addValue("remarks", str(r, "remarks"))
			.addValue("spjangcd", str(r, "spjangcd").isEmpty() ? TenantContext.get() : str(r, "spjangcd"))
			.addValue("divicd", nullIfEmpty(str(r, "divicd")))
			.addValue("rowseq", digits(str(r, "rowseq")).isEmpty() ? null : Long.valueOf(digits(str(r, "rowseq"))));

		if (org != null && sameKey) {
			sqlRunner.execute("""
				UPDATE TB_J4011
				   SET noseq = :noseq, incclafi = :incclafi, incname = :incname, holdinteryn = :holdinteryn, paydetype = :paydetype,
				       taxrate = :taxrate, paysum = :paysum, usepay = :usepay, surpay = :surpay, holdmonth = :holdmonth,
				       interate = :interate, incotax = :incotax, rtax = :rtax, nttax = :nttax, taxdel = :taxdel,
				       chagamt = :chagamt, remarks = :remarks, spjangcd = :spjangcd, divicd = :divicd,
				       rowseq = ISNULL(:rowseq, rowseq)
				 WHERE custcd = :custcd AND seq = :seq AND paybasic = :pb AND paydate = :pd
				""", p);
			return;
		}
		if (org != null) deleteKey(custcd, org);
		sqlRunner.execute("""
			INSERT INTO TB_J4011 (custcd, seq, paybasic, paydate, noseq, incclafi, incname, holdinteryn, paydetype, taxrate,
			                      paysum, usepay, surpay, holdmonth, interate, incotax, rtax, nttax, taxdel, chagamt, remarks,
			                      spjangcd, divicd, rowseq)
			VALUES (:custcd, :seq, :pb, :pd, :noseq, :incclafi, :incname, :holdinteryn, :paydetype, :taxrate,
			        :paysum, :usepay, :surpay, :holdmonth, :interate, :incotax, :rtax, :nttax, :taxdel, :chagamt, :remarks,
			        :spjangcd, :divicd, :rowseq)
			""", p);
	}

	@Transactional
	public void save(Map<String, Object> row, Map<String, Object> org) { saveOne(custcd(), row, org, ""); }

	@Transactional
	public void delete(Map<String, Object> key) {
		if (str(key, "seq").isEmpty()) throw new IllegalArgumentException("해당자료가 없습니다.");
		deleteKey(custcd(), key);
	}

	// ── 엑셀 (원본 d_j4011_input_pop_exl2 : 귀속월 · 소득자별 집계) ──

	public List<Map<String, Object>> excelSum(String ym1, String ym2) {
		return sqlRunner.getRows("""
			SELECT A.seq, B.comname, B.saupnum, B.rnum, B.forernum, B.foreryn,
			       SUM(A.paysum) AS paysum, SUM(A.usepay) AS usepay, SUM(A.surpay) AS surpay, SUM(A.incotax) AS incotax,
			       SUM(A.rtax) AS rtax, SUM(A.nttax) AS nttax, SUM(A.taxdel) AS taxdel, COUNT(A.seq) AS cnt
			  FROM TB_J4011 A
			  JOIN TB_J3010 B ON B.custcd = A.custcd AND B.seq = A.seq AND B.clafi = :clafi
			 WHERE A.custcd = :custcd AND A.spjangcd = :spjangcd AND A.paybasic BETWEEN :ym1 AND :ym2
			 GROUP BY A.seq, B.comname, B.saupnum, B.rnum, B.forernum, B.foreryn
			 ORDER BY B.comname
			""", base().addValue("ym1", digits(ym1)).addValue("ym2", digits(ym2)));
	}

	// ── 일괄입력 팝업 ─────────────────────────────────────

	public List<Map<String, Object>> paydates() {
		return sqlRunner.getRows(
			"SELECT DISTINCT paydate FROM TB_J4011 WHERE custcd = :custcd AND ISNULL(paydate, '') <> '' ORDER BY paydate DESC", base());
	}

	/** 원본 d_j4011_input_pop (tb_j3010 에는 spjangcd 칸이 없어 회사 · 소득구분 · 번호로 찾음) */
	public List<Map<String, Object>> popList(String paydate) {
		return sqlRunner.getRows("""
			SELECT A.seq, B.comname, B.saupnum, B.forernum, B.rnum, B.foreryn, ISNULL(B.resclafi, '1') AS resclafi,
			       A.paybasic, A.paydate, A.noseq, A.incclafi, A.incname, A.holdinteryn, A.paydetype, A.taxrate,
			       A.paysum, A.usepay, A.surpay, A.holdmonth, A.interate, A.incotax, A.rtax, A.nttax, A.taxdel, A.chagamt,
			       A.remarks, A.spjangcd, A.divicd,
			       (SELECT TOP 1 divinm FROM tb_jc002 WHERE custcd = A.custcd AND spjangcd = A.spjangcd AND divicd = A.divicd) AS divinm,
			       A.spdate, A.spnum, A.rowseq
			  FROM TB_J4011 A
			  LEFT JOIN TB_J3010 B ON B.custcd = A.custcd AND B.seq = A.seq AND B.clafi = :clafi
			 WHERE A.custcd = :custcd AND A.paydate = :pd
			 ORDER BY A.rowseq, B.comname
			""", base().addValue("pd", digits(paydate)));
	}

	public List<Map<String, Object>> earners() {
		return sqlRunner.getRows("""
			SELECT seq, comname, saupnum, rnum, forernum, foreryn, ISNULL(resclafi, '1') AS resclafi
			  FROM TB_J3010
			 WHERE custcd = :custcd AND clafi = :clafi AND ISNULL(conyn, '0') = '0'
			 ORDER BY comname
			""", base());
	}

	@SuppressWarnings("unchecked")
	@Transactional
	public int saveBatch(List<Map<String, Object>> rows, List<Map<String, Object>> deleted) {
		String custcd = custcd();
		if (deleted != null) for (Map<String, Object> d : deleted) deleteKey(custcd, d);
		int n = 0;
		if (rows != null) for (Map<String, Object> r : rows) {
			saveOne(custcd, r, (Map<String, Object>) r.get("_org"), str(r, "rowseq").isEmpty() ? "" : str(r, "rowseq") + "번째 줄 : ");
			n++;
		}
		return n;
	}

	/** 원본 팝업 삭제 [예] : 그 귀속월 · 지급일의 이 사업장 자료를 모두 지움 */
	@Transactional
	public int deleteAll(String paybasic, String paydate) {
		if (digits(paydate).isEmpty()) throw new IllegalArgumentException("지급일을 고르세요.");
		return sqlRunner.execute(
			"DELETE FROM TB_J4011 WHERE custcd = :custcd AND spjangcd = :spjangcd AND paybasic = :pb AND paydate = :pd",
			base().addValue("pb", digits(paybasic)).addValue("pd", digits(paydate)));
	}

	// ── 급여소득복사 (원본 wf_paycopy) ─────────────────────

	public Map<String, Object> copyCheck(String srcPaydate, String newPaybasic, String newPaydate) {
		MapSqlParameterSource p = base().addValue("src", digits(srcPaydate)).addValue("nb", digits(newPaybasic)).addValue("nd", digits(newPaydate));
		Map<String, Object> s = sqlRunner.getRow("SELECT TOP 1 paybasic FROM TB_J4011 WHERE spjangcd = :spjangcd AND paydate = :src", p);
		Map<String, Object> c = sqlRunner.getRow("SELECT COUNT(*) AS cnt FROM TB_J4011 WHERE spjangcd = :spjangcd AND paybasic = :nb AND paydate = :nd", p);
		Map<String, Object> m = new HashMap<>();
		m.put("srcPaybasic", str(s, "paybasic"));
		m.put("exists", c == null ? 0 : Integer.parseInt(str(c, "cnt").isEmpty() ? "0" : str(c, "cnt")));
		return m;
	}

	/** 전표 연결(spdate · spnum · spcheck)은 새 자료로 옮기지 않음 (사업소득 복사와 같음) */
	@Transactional
	public int copy(String srcPaydate, String srcPaybasic, String newPaybasic, String newPaydate, boolean replace) {
		String nb = digits(newPaybasic), nd = digits(newPaydate);
		checkYm(nb, "귀속년월");
		checkDate(nd, "지급일자");
		if (digits(srcPaydate).isEmpty() || digits(srcPaybasic).isEmpty())
			throw new IllegalArgumentException("복사하고자 하는 지급일자를 다시 선택하세요.");
		if (nd.equals(digits(srcPaydate)) && nb.equals(digits(srcPaybasic)))
			throw new IllegalArgumentException("원본과 같은 귀속년월 · 지급일자로는 복사할 수 없습니다.");
		MapSqlParameterSource p = base().addValue("sb", digits(srcPaybasic)).addValue("sd", digits(srcPaydate)).addValue("nb", nb).addValue("nd", nd);
		Map<String, Object> c = sqlRunner.getRow("SELECT COUNT(*) AS cnt FROM TB_J4011 WHERE spjangcd = :spjangcd AND paybasic = :nb AND paydate = :nd", p);
		if (c != null && !"0".equals(str(c, "cnt"))) {
			if (!replace) throw new IllegalStateException("이미 등록되어있습니다.");
			sqlRunner.execute("DELETE FROM TB_J4011 WHERE spjangcd = :spjangcd AND paybasic = :nb AND paydate = :nd", p);
		}
		return sqlRunner.execute("""
			INSERT INTO TB_J4011 (custcd, seq, paybasic, paydate, noseq, incclafi, incname, holdinteryn, paydetype, taxrate,
			                      paysum, usepay, surpay, holdmonth, interate, incotax, rtax, nttax, taxdel, chagamt, remarks,
			                      spjangcd, divicd, rowseq)
			SELECT custcd, seq, :nb, :nd, noseq, incclafi, incname, holdinteryn, paydetype, taxrate,
			       paysum, usepay, surpay, holdmonth, interate, incotax, rtax, nttax, taxdel, chagamt, remarks,
			       spjangcd, divicd, rowseq
			  FROM TB_J4011
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND paybasic = :sb AND paydate = :sd
			""", p);
	}
}
