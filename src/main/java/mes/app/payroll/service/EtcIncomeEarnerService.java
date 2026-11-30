package mes.app.payroll.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import javax.transaction.Transactional;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 기타소득자등록 (원본 w_j4010 / d_j4010_list · d_j4010_input)
 * 테이블 TB_J3010 (clafi = '2'), 급여 TB_J4011
 */
@Slf4j
@Service
public class EtcIncomeEarnerService {

	public static final String CLAFI = "2";

	@Autowired
	SqlRunner sqlRunner;

	private String custcd() {
		Map<String, Object> row = sqlRunner.getRow("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource().addValue("s", TenantContext.get()));
		return row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim();
	}

	private static String str(Map<String, Object> m, String k) {
		Object v = m.get(k);
		return v == null ? "" : v.toString().trim();
	}

	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }

	private static String likeVal(String v) { return v == null || v.trim().isEmpty() ? "%" : v.trim(); }

	private static String nz(String v, String d) { return v == null || v.isEmpty() ? d : v; }

	private static String nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }

	public Map<String, Object> codes() {
		Map<String, Object> m = new HashMap<>();
		m.put("bank", sqlRunner.getRows(
			"SELECT bankcd AS v, banknm AS n FROM TB_XBANK WHERE subcd = '0000' ORDER BY bankcd", new MapSqlParameterSource()));
		return m;
	}

	private static final String COLS = """
		SELECT custcd, clafi, seq, condate, saupnum, comname, resclafi, foreryn, rnum, forernum, pername,
		       comzipcd, comaddr1, comaddr2, jobclafi, ISNULL(conyn, '0') AS conyn, bankcd,
		       (SELECT TOP 1 banknm FROM TB_XBANK WHERE bankcd = TB_J3010.bankcd AND subcd = '0000') AS banknm,
		       accnum, remark
		  FROM TB_J3010
		""";

	/** 원본 d_j4010_list : 소득자명 · 주민번호(외국인번호) · 계약 */
	public List<Map<String, Object>> list(String pernm, String rnum, String conyn) {
		String rn = digits(rnum).isEmpty() ? (rnum == null ? "" : rnum.trim()) : digits(rnum);
		return sqlRunner.getRows(COLS + """
			 WHERE custcd = :custcd AND clafi = :clafi
			   AND comname LIKE :comnm + '%'
			   AND (rnum LIKE :rnum + '%' OR forernum LIKE :rnum + '%')
			   AND ISNULL(conyn, '0') LIKE :conyn + '%'
			 ORDER BY seq
			""", new MapSqlParameterSource().addValue("custcd", custcd()).addValue("clafi", CLAFI)
			.addValue("comnm", likeVal(pernm)).addValue("rnum", likeVal(rn)).addValue("conyn", likeVal(conyn)));
	}

	private Map<String, Object> one(String custcd, String seq) {
		return sqlRunner.getRow(COLS + " WHERE custcd = :custcd AND clafi = :clafi AND seq = :seq",
			new MapSqlParameterSource().addValue("custcd", custcd).addValue("clafi", CLAFI).addValue("seq", seq));
	}

	/**
	 * 저장 (원본 ue_Validation + ue_save).
	 * @param force "1" 이면 「이미 등록되었습니다(사업자번호)」 확인에 [예] 한 것
	 */
	@Transactional
	public Map<String, Object> save(Map<String, Object> r, String force) {
		String custcd = custcd();
		String seq = str(r, "seq");
		boolean isNew = seq.isEmpty();

		String condate = digits(str(r, "condate"));
		String saupnum = digits(str(r, "saupnum"));
		String comname = str(r, "comname");
		String rnum    = digits(str(r, "rnum"));

		if (!condate.isEmpty()) {
			try { LocalDate.parse(condate, DateTimeFormatter.BASIC_ISO_DATE); }
			catch (Exception e) { throw new IllegalArgumentException("계약일자가 올바르지 않습니다."); }
		}
		if (!saupnum.isEmpty() && saupnum.length() != 10) throw new IllegalArgumentException("사업자등록번호는 10자리입니다.");
		if (isNew && !saupnum.isEmpty() && !BizIncomeEarnerService.validSaupnum(saupnum))
			throw new IllegalArgumentException("사업자등록번호가 올바르지 않습니다.");
		if (comname.isEmpty()) throw new IllegalArgumentException("사업소득자명칭을 입력하십시오.");
		if (comname.length() > 50) throw new IllegalArgumentException("기타소득자명칭은 50자까지 입력할 수 있습니다.");
		if (!rnum.isEmpty() && rnum.length() != 13) throw new IllegalArgumentException("주민등록번호를 13자리 모두 입력하십시오.");

		Map<String, Object> result = new HashMap<>();
		Map<String, Object> before = isNew ? null : one(custcd, seq);
		if (!isNew && before == null) throw new IllegalStateException("수정할 자료를 찾을 수 없습니다. 다시 조회하세요.");

		// 원본 ue_Validation : 다른 기타소득자에 같은 주민번호가 있으면 막는다 (원본은 rum 오타로 실제로는 동작하지 않았음)
		//  이미 쌓인 중복 자료를 고칠 수 있게, 수정 때는 주민번호를 바꿨을 때만 검사
		if (!rnum.isEmpty() && (before == null || !rnum.equals(digits(str(before, "rnum"))))) {
			Map<String, Object> d = sqlRunner.getRow(
				"SELECT TOP 1 comname FROM TB_J3010 WHERE custcd = :c AND clafi = :clafi AND rnum = :v AND seq <> :seq",
				new MapSqlParameterSource().addValue("c", custcd).addValue("clafi", CLAFI).addValue("v", rnum).addValue("seq", seq));
			if (d != null) throw new IllegalStateException(str(d, "comname") + ": 동일한 주민등록번호가 있습니다.  확인하세요.");
		}
		// 새 자료 : 같은 사업자번호가 있으면 「이미 등록되었습니다. 계속 진행하시겠습니까?」 — [아니오]면 그 행으로
		if (isNew && !saupnum.isEmpty() && !"1".equals(force)) {
			Map<String, Object> d = sqlRunner.getRow("SELECT TOP 1 seq FROM TB_J3010 WHERE custcd = :c AND clafi = :clafi AND saupnum = :v",
				new MapSqlParameterSource().addValue("c", custcd).addValue("clafi", CLAFI).addValue("v", saupnum));
			if (d != null) { result.put("confirm", "saupnum"); result.put("seq", str(d, "seq")); return result; }
		}

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("clafi", CLAFI)
			.addValue("condate", condate).addValue("saupnum", saupnum).addValue("comname", comname)
			.addValue("resclafi", nz(str(r, "resclafi"), "1")).addValue("foreryn", nz(str(r, "foreryn"), "1"))
			.addValue("rnum", rnum).addValue("forernum", str(r, "forernum")).addValue("pername", str(r, "pername"))
			.addValue("comzipcd", str(r, "comzipcd")).addValue("comaddr1", str(r, "comaddr1")).addValue("comaddr2", str(r, "comaddr2"))
			.addValue("conyn", "1".equals(str(r, "conyn")) ? "1" : "0")
			.addValue("bankcd", nullIfEmpty(str(r, "bankcd"))).addValue("accnum", str(r, "accnum"))
			.addValue("remark", str(r, "remark"));

		if (isNew) {
			seq = nextSeq(custcd);
			p.addValue("seq", seq);
			sqlRunner.execute("""
				INSERT INTO TB_J3010 (custcd, clafi, seq, condate, saupnum, comname, resclafi, foreryn, rnum, forernum, pername,
				                      comzipcd, comaddr1, comaddr2, conyn, bankcd, accnum, remark)
				VALUES (:custcd, :clafi, :seq, :condate, :saupnum, :comname, :resclafi, :foreryn, :rnum, :forernum, :pername,
				        :comzipcd, :comaddr1, :comaddr2, :conyn, :bankcd, :accnum, :remark)
				""", p);
		} else {
			p.addValue("seq", seq);
			sqlRunner.execute("""
				UPDATE TB_J3010
				   SET condate = :condate, saupnum = :saupnum, comname = :comname, resclafi = :resclafi, foreryn = :foreryn,
				       rnum = :rnum, forernum = :forernum, pername = :pername,
				       comzipcd = :comzipcd, comaddr1 = :comaddr1, comaddr2 = :comaddr2, conyn = :conyn,
				       bankcd = :bankcd, accnum = :accnum, remark = :remark
				 WHERE custcd = :custcd AND clafi = :clafi AND seq = :seq
				""", p);
		}
		result.put("seq", seq);
		return result;
	}

	/** 등록번호 : 오늘날짜(8) + (기타소득 최대 seq 끝 5자리 + 1) — 사업소득자등록과 같은 규칙 */
	private String nextSeq(String custcd) {
		Map<String, Object> m = sqlRunner.getRow(
			"SELECT MAX(seq) AS seq FROM TB_J3010 WITH (UPDLOCK, HOLDLOCK) WHERE custcd = :custcd AND clafi = :clafi",
			new MapSqlParameterSource().addValue("custcd", custcd).addValue("clafi", CLAFI));
		String max = m == null || m.get("seq") == null ? "" : String.valueOf(m.get("seq")).trim();
		long n = 1;
		if (max.length() >= 5) {
			try { n = Long.parseLong(max.substring(max.length() - 5)) + 1; } catch (NumberFormatException ignore) { n = 1; }
		}
		return LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + String.format("%05d", n);
	}

	/** 원본 ue_delete : 기타소득 급여(TB_J4011)가 있으면 막고, 등록번호 + 명칭이 같은 행만 지움 */
	@Transactional
	public void delete(String seq, String comname) {
		if (seq == null || seq.isBlank()) throw new IllegalArgumentException("삭제할 자료가 없습니다.");
		Map<String, Object> c = sqlRunner.getRow(
			"SELECT COUNT(*) AS cnt FROM TB_J4011 WHERE spjangcd = :spjangcd AND seq = :seq",
			new MapSqlParameterSource().addValue("spjangcd", TenantContext.get()).addValue("seq", seq.trim()));
		if (c != null && c.get("cnt") != null && ((Number) c.get("cnt")).intValue() > 0)
			throw new IllegalStateException("등록된 급여자료가 있습니다.");
		sqlRunner.execute("DELETE FROM TB_J3010 WHERE custcd = :custcd AND clafi = :clafi AND seq = :seq AND comname = :comname",
			new MapSqlParameterSource().addValue("custcd", custcd()).addValue("clafi", CLAFI)
				.addValue("seq", seq.trim()).addValue("comname", comname == null ? "" : comname));
	}
}
