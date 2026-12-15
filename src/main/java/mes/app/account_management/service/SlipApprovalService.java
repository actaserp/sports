package mes.app.account_management.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import javax.transaction.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 전표입력 전자결재(상신·취소) · 첨부파일 — PB w_tb_aa009 의 wf_appinsert / wf_appcancel / wf_attachfile / wf_filesave.
 *
 * 키
 *  - 결재번호 appnum      = spdate + spnum + spjangcd
 *  - 전표 PDF (TB_AA010PDF)  spdate = appnum + 사업자번호(숫자 10자리)
 *  - 첨부    (TB_AA010ATCH) spdate = 'AJ' + appnum      (PB 와 같은 키, 사업자번호 없음)
 *
 * appgubun : 001 상신 / 101 결재 / 111 결재중 / 121 참조 / 131 반려 / 301 전결
 */
@Slf4j
@Service
public class SlipApprovalService {

	@Autowired
	SqlRunner sqlRunner;

	// ───────────────────────── 공통 ─────────────────────────

	public Map<String, String> biz() {
		String spjangcd = TenantContext.get();
		Map<String, Object> row = sqlRunner.getRow(
			"SELECT custcd, saupnum FROM tb_xa012 WHERE spjangcd = :spjangcd",
			new MapSqlParameterSource("spjangcd", spjangcd));
		Map<String, String> m = new HashMap<>();
		m.put("spjangcd", spjangcd);
		m.put("custcd", row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim());
		m.put("saupnum", row == null || row.get("saupnum") == null ? "" : String.valueOf(row.get("saupnum")).replaceAll("[^0-9]", ""));
		return m;
	}

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

	private MapSqlParameterSource keyParam(Map<String, String> b, String spdate, String spnum) {
		return new MapSqlParameterSource()
			.addValue("custcd", b.get("custcd"))
			.addValue("spjangcd", b.get("spjangcd"))
			.addValue("spdate", spdate)
			.addValue("spnum", spnum);
	}

	/** tb_xenv.approflag = '1' 이면 전자결재 사용 (PB is_appflag) */
	public boolean useApproval(Map<String, String> b) {
		Map<String, Object> r = sqlRunner.getRow(
			"SELECT approflag, junpyoprt FROM tb_xenv WHERE custcd = :custcd AND spjangcd = :spjangcd",
			new MapSqlParameterSource().addValue("custcd", b.get("custcd")).addValue("spjangcd", b.get("spjangcd")));
		return r != null && "1".equals(s(r.get("approflag")));
	}

	public String defaultPrintType(Map<String, String> b) {
		Map<String, Object> r = sqlRunner.getRow(
			"SELECT junpyoprt FROM tb_xenv WHERE custcd = :custcd AND spjangcd = :spjangcd",
			new MapSqlParameterSource().addValue("custcd", b.get("custcd")).addValue("spjangcd", b.get("spjangcd")));
		String v = r == null ? "" : s(r.get("junpyoprt"));
		v = v.replaceFirst("^0+", "");
		return v.isEmpty() ? "1" : v;
	}

	private Map<String, Object> head(Map<String, String> b, String spdate, String spnum) {
		return sqlRunner.getRow("""
			SELECT appgubun, appnum, appperid, appdate, subject
			  FROM TB_AA009 WITH (NOLOCK)
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", keyParam(b, spdate, spnum));
	}

	private void checkMagam(Map<String, String> b, String spdate) {
		Map<String, Object> r = sqlRunner.getRow("""
			SELECT COUNT(endyn) AS cnt FROM tb_aa050
			 WHERE yyyymm = LEFT(:spdate, 6) AND endyn = 'Y' AND custcd = :custcd AND spjangcd = :spjangcd
			""", keyParam(b, spdate, ""));
		if (r != null && Integer.parseInt(s(r.get("cnt")).isEmpty() ? "0" : s(r.get("cnt"))) > 0)
			throw new IllegalStateException("마감 이월된 자료가 있습니다. 이월취소 후 처리하세요.");
	}

	/** 화면 표시용: 전자결재 사용 여부 · 결재 상태 · 첨부 파일명 */
	public Map<String, Object> info(String spdate, String spnum, String perid) {
		Map<String, String> b = biz();
		Map<String, Object> m = new HashMap<>();
		m.put("approflag", useApproval(b) ? "1" : "0");
		m.put("printType", defaultPrintType(b));
		m.put("perid", perid);
		if (spnum == null || spnum.isBlank()) return m;
		Map<String, Object> h = head(b, spdate, spnum);
		if (h != null) {
			m.put("appgubun", s(h.get("appgubun")));
			m.put("appperid", s(h.get("appperid")));
			m.put("appdate", s(h.get("appdate")));
		}
		Map<String, Object> a = sqlRunner.getRow(
			"SELECT filename FROM TB_AA010ATCH WHERE spdate = :k",
			new MapSqlParameterSource("k", "AJ" + spdate + spnum + b.get("spjangcd")));
		m.put("attachName", a == null ? "" : s(a.get("filename")));
		return m;
	}

	// ───────────────────────── 상신 ─────────────────────────

	/**
	 * 상신 (PB [전자결재] → 전표 PDF 저장 → wf_appinsert).
	 * @return 전표 PDF 키 (NCP 업로드용)
	 */
	@Transactional
	public String submit(String spdate, String spnum, String perid, String printType, byte[] pdf) {
		Map<String, String> b = biz();
		if (!useApproval(b)) throw new IllegalStateException("전자결재를 사용하지 않는 사업장입니다.");
		if (perid == null || perid.isBlank()) throw new IllegalStateException("사원 정보가 없어 상신할 수 없습니다.");
		checkMagam(b, spdate);

		Map<String, Object> h = head(b, spdate, spnum);
		if (h == null) throw new IllegalArgumentException("저장된 전표가 아닙니다. 먼저 저장하세요.");
		String appgubun = s(h.get("appgubun"));
		if (!appgubun.isEmpty() && !"131".equals(appgubun))
			throw new IllegalStateException("이미 상신된 전표입니다.");

		String spjangcd = b.get("spjangcd");
		String appnum = spdate + spnum + spjangcd;
		String pdfKey = appnum + b.get("saupnum");
		String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);

		MapSqlParameterSource p = keyParam(b, spdate, spnum)
			.addValue("appnum", appnum)
			.addValue("perid", perid)
			.addValue("today", today)
			.addValue("now", LocalDateTime.now())
			.addValue("title", s(h.get("subject")))
			.addValue("prtflag", printType)
			.addValue("pdfKey", pdfKey)
			.addValue("filename", appnum + ".pdf")
			.addValue("pdf", pdf);

		// 결재라인 (tb_e064, 문서구분 101 전표)
		List<Map<String, Object>> lines = sqlRunner.getRows("""
			SELECT seq, kcperid, gubun
			  FROM tb_e064
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND perid = :perid AND papercd = '101'
			 ORDER BY seq
			""", p);
		if (lines == null || lines.isEmpty()) throw new IllegalStateException("결재라인이 등록 되어 있지 않습니다!");

		// 전표 PDF
		sqlRunner.execute("DELETE FROM TB_AA010PDF WHERE spdate = :pdfKey", p);
		sqlRunner.execute("""
			INSERT INTO TB_AA010PDF (spdate, filename, pdf_data) VALUES (:pdfKey, :filename, :pdf)
			""", p);

		// 반려(131) 건 재상신 : 이전 결재문서 삭제
		if ("131".equals(appgubun)) {
			sqlRunner.execute("DELETE FROM tb_e080 WHERE custcd = :custcd AND spjangcd = :spjangcd AND appnum = :appnum", p);
		}

		for (Map<String, Object> l : lines) {
			String seq = s(l.get("seq"));
			MapSqlParameterSource lp = new MapSqlParameterSource(p.getValues())
				.addValue("seq", l.get("seq"))
				.addValue("kcperid", s(l.get("kcperid")))
				.addValue("flag", "1".equals(seq.replaceFirst("^0+", "")) ? "1" : "0")
				.addValue("gubun", s(l.get("gubun")));
			sqlRunner.execute("""
				INSERT INTO tb_e080 (custcd, spjangcd, appnum, appperid, seq, flag, repodate, papercd,
				                     repoperid, title, appgubun, inperid, indate, adflag, prtflag, gubun)
				VALUES (:custcd, :spjangcd, :appnum, :kcperid, :seq, :flag, :spdate, '101',
				        :perid, :title, '001', :perid, :today, '0', :prtflag, :gubun)
				""", lp);
		}

		sqlRunner.execute("""
			UPDATE TB_AA009
			   SET appgubun = '001', appdate = :today, appperid = :perid, appnum = :appnum, prtflag = :prtflag
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", p);
		return pdfKey;
	}

	// ───────────────────────── 취소 ─────────────────────────

	@Transactional
	public void cancel(String spdate, String spnum, String perid) {
		Map<String, String> b = biz();
		checkMagam(b, spdate);
		Map<String, Object> h = head(b, spdate, spnum);
		if (h == null) throw new IllegalArgumentException("전표를 찾을 수 없습니다.");
		if (!"001".equals(s(h.get("appgubun"))))
			throw new IllegalStateException("상신 상태인 전표만 취소할 수 있습니다. (결재가 진행됐거나 상신하지 않은 전표)");
		if (!s(h.get("appperid")).equals(perid))
			throw new IllegalStateException("상신한 사람만 취소할 수 있습니다.");

		String appnum = s(h.get("appnum")).isEmpty() ? spdate + spnum + b.get("spjangcd") : s(h.get("appnum"));
		MapSqlParameterSource p = keyParam(b, spdate, spnum).addValue("appnum", appnum).addValue("perid", perid);

		sqlRunner.execute("""
			DELETE FROM tb_e080 WHERE custcd = :custcd AND spjangcd = :spjangcd AND appnum = :appnum AND repoperid = :perid
			""", p);
		sqlRunner.execute("""
			UPDATE TB_AA009 SET appgubun = NULL, appdate = NULL, appperid = NULL, appnum = NULL
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", p);
		// PB 는 spdate = appnum 으로 지워 사업자번호가 붙은 PDF 가 남는다 → 앞부분 일치로 지운다
		sqlRunner.execute("DELETE FROM TB_AA010PDF WHERE spdate LIKE :appnum + '%'", p);
	}

	// ───────────────────────── 첨부 ─────────────────────────

	public String attachKey(String spdate, String spnum) {
		return "AJ" + spdate + spnum + TenantContext.get();
	}

	/** wf_filesave : 같은 키 삭제 후 INSERT + pdf_data */
	@Transactional
	public String saveAttach(String spdate, String spnum, String filename, byte[] data) {
		Map<String, String> b = biz();
		if (!useApproval(b)) throw new IllegalStateException("전자결재를 사용하는 사업장만 첨부할 수 있습니다.");
		if (head(b, spdate, spnum) == null) throw new IllegalArgumentException("저장된 전표가 아닙니다.");
		String key = attachKey(spdate, spnum);
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("k", key).addValue("fn", filename).addValue("fp", filename).addValue("data", data);
		sqlRunner.execute("DELETE FROM TB_AA010ATCH WHERE spdate = :k", p);
		sqlRunner.execute("""
			INSERT INTO TB_AA010ATCH (spdate, filename, filepath, flag, pdf_data) VALUES (:k, :fn, :fp, '0', :data)
			""", p);
		return key;
	}

	@Transactional
	public void deleteAttach(String spdate, String spnum) {
		sqlRunner.execute("DELETE FROM TB_AA010ATCH WHERE spdate = :k",
			new MapSqlParameterSource("k", attachKey(spdate, spnum)));
	}

	// ─────────────── 전표일자 변경 시 결재 해제 (PB 전표일자변경) ───────────────

	/** 결재 칸을 비우고, 상신(001) 상태의 결재문서만 지운다. 진행중/완료 문서는 남긴다. */
	public void clearOnDateChange(String custcd, String spjangcd, String spdate, String spnum) {
		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("spdate", spdate).addValue("spnum", spnum)
			.addValue("appnum", spdate + spnum + spjangcd);
		sqlRunner.execute("""
			DELETE FROM tb_e080 WHERE custcd = :custcd AND spjangcd = :spjangcd AND appnum = :appnum AND appgubun = '001'
			""", p);
		sqlRunner.execute("""
			UPDATE TB_AA009 SET appgubun = NULL, appdate = NULL, appperid = NULL, appnum = NULL
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", p);
	}
}
