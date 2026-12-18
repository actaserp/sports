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
		Map<String, Object> row = one(
			"SELECT custcd, saupnum FROM tb_xa012 WHERE spjangcd = :spjangcd",
			new MapSqlParameterSource("spjangcd", spjangcd));
		Map<String, String> m = new HashMap<>();
		m.put("spjangcd", spjangcd);
		m.put("custcd", row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim());
		m.put("saupnum", row == null || row.get("saupnum") == null ? "" : String.valueOf(row.get("saupnum")).replaceAll("[^0-9]", ""));
		return m;
	}

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

	/** 한 행 조회. SqlRunner.getRow 는 0건이면 ERROR 로그를 남겨서 getRows 로 대신한다 */
	private Map<String, Object> one(String sql, MapSqlParameterSource p) {
		List<Map<String, Object>> rows = sqlRunner.getRows(sql, p);
		return rows == null || rows.isEmpty() ? null : rows.get(0);
	}

	private MapSqlParameterSource keyParam(Map<String, String> b, String spdate, String spnum) {
		return new MapSqlParameterSource()
			.addValue("custcd", b.get("custcd"))
			.addValue("spjangcd", b.get("spjangcd"))
			.addValue("spdate", spdate)
			.addValue("spnum", spnum);
	}

	/** tb_xenv.approflag = '1' 이면 전자결재 사용 (PB is_appflag) */
	public boolean useApproval(Map<String, String> b) {
		Map<String, Object> r = one(
			"SELECT approflag, junpyoprt FROM tb_xenv WHERE custcd = :custcd AND spjangcd = :spjangcd",
			new MapSqlParameterSource().addValue("custcd", b.get("custcd")).addValue("spjangcd", b.get("spjangcd")));
		return r != null && "1".equals(s(r.get("approflag")));
	}

	public String defaultPrintType(Map<String, String> b) {
		Map<String, Object> r = one(
			"SELECT junpyoprt FROM tb_xenv WHERE custcd = :custcd AND spjangcd = :spjangcd",
			new MapSqlParameterSource().addValue("custcd", b.get("custcd")).addValue("spjangcd", b.get("spjangcd")));
		String v = r == null ? "" : s(r.get("junpyoprt"));
		v = v.replaceFirst("^0+", "");
		return v.isEmpty() ? "1" : v;
	}

	private Map<String, Object> head(Map<String, String> b, String spdate, String spnum) {
		return one("""
			SELECT appgubun, appnum, appperid, appdate, subject
			  FROM TB_AA009 WITH (NOLOCK)
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", keyParam(b, spdate, spnum));
	}

	private void checkMagam(Map<String, String> b, String spdate) {
		Map<String, Object> r = one("""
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
		Map<String, Object> a = one(
			"SELECT filename FROM TB_AA010ATCH WHERE spdate = :k",
			new MapSqlParameterSource("k", "AJ" + spdate + spnum + b.get("spjangcd")));
		m.put("attachName", a == null ? "" : s(a.get("filename")));
		return m;
	}

	// ───────────────────────── 상신 ─────────────────────────

	/**
	 * 상신 1단계 (PB [전자결재] 앞부분) : 검사 → 전표 PDF 를 TB_AA010PDF 에 저장.
	 * 이 다음에 NCP 업로드(PB /appkey)를 하고, 성공해야 2단계 appinsert 를 부른다.
	 *  ※ PB 는 /appkey 호출이 실패하면 wf_appinsert 를 하지 않는다 → 결재는 안 올라가고 PDF 만 남는다. 웹도 같다.
	 * @return 전표 PDF 키 (= PB ls_keys[1])
	 */
	@Transactional
	public String preparePdf(String spdate, String spnum, String perid, String printType, byte[] pdf) {
		Map<String, String> b = biz();
		MapSqlParameterSource p = check(b, spdate, spnum, perid);
		String pdfKey = spdate + spnum + b.get("spjangcd") + b.get("saupnum");
		// ※ PB 차이(결과 같음) : PB 는 행이 없을 때만 INSERT(filepath, flag '0') 하고 UPDATEBLOB. flag 를 읽는 곳이 없어 지우고 다시 넣는다.
		// ※ PB 고객사 S_KRU 는 키에 사업자번호를 붙이지 않는다 (다른 서버 사용) — 이 프로젝트와 무관해 옮기지 않음
		p.addValue("pdfKey", pdfKey).addValue("filename", pdfKey + ".pdf").addValue("pdf", pdf);
		sqlRunner.execute("DELETE FROM TB_AA010PDF WHERE spdate = :pdfKey", p);
		sqlRunner.execute("INSERT INTO TB_AA010PDF (spdate, filename, pdf_data) VALUES (:pdfKey, :filename, :pdf)", p);
		return pdfKey;
	}

	/** 상신 2단계 (PB wf_appinsert) : 결재라인대로 tb_e080 · TB_AA009 상신(001) */
	@Transactional
	public void appinsert(String spdate, String spnum, String perid, String printType) {
		Map<String, String> b = biz();
		MapSqlParameterSource p = check(b, spdate, spnum, perid);
		Map<String, Object> h = head(b, spdate, spnum);
		String appgubun = s(h.get("appgubun"));
		String appnum = spdate + spnum + b.get("spjangcd");
		p.addValue("appnum", appnum)
			.addValue("today", LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE))
			.addValue("title", s(h.get("subject")))
			.addValue("prtflag", printType);

		List<Map<String, Object>> lines = lines(p);
		// 반려(131) 건 재상신 : 본인이 올린 이전 결재문서 삭제 (PB wf_appinsert 와 같음)
		if ("131".equals(appgubun)) {
			sqlRunner.execute("DELETE FROM tb_e080 WHERE custcd = :custcd AND spjangcd = :spjangcd AND appnum = :appnum AND repoperid = :perid", p);
		}
		for (Map<String, Object> l : lines) {
			String seq = s(l.get("seq"));
			MapSqlParameterSource lp = new MapSqlParameterSource(p.getValues())
				.addValue("seq", l.get("seq"))
				.addValue("kcperid", s(l.get("kcperid")))
				// PB : IF ls_seq = '1' — 문자 그대로 비교. seq 가 '01' 처럼 저장돼 있으면 첫 결재자도 flag '0' 이 된다 (PB 동작 그대로)
				.addValue("flag", "1".equals(seq) ? "1" : "0")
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
	}

	/** 상신 검사 (PB [전자결재] 버튼 앞부분 · 1·2단계 모두 다시 검사) */
	private MapSqlParameterSource check(Map<String, String> b, String spdate, String spnum, String perid) {
		if (!useApproval(b)) throw new IllegalStateException("전자결재 신청을 해야 사용가능합니다. 문의 부탁드립니다.");
		if (perid == null || perid.isBlank()) throw new IllegalStateException("사용자등록 화면에서 사원번호를 등록하세요.");
		checkMagam(b, spdate);
		Map<String, Object> h = head(b, spdate, spnum);
		if (h == null) throw new IllegalArgumentException("저장된 전표가 아닙니다. 먼저 저장하세요.");
		String appgubun = s(h.get("appgubun"));
		if (!appgubun.isEmpty() && !"131".equals(appgubun)) throw new IllegalStateException("이미 결재상신 되었습니다!");
		MapSqlParameterSource p = keyParam(b, spdate, spnum).addValue("perid", perid);
		lines(p);
		return p;
	}

	/** 결재라인 (tb_e064, 문서구분 101 전표) */
	private List<Map<String, Object>> lines(MapSqlParameterSource p) {
		List<Map<String, Object>> lines = sqlRunner.getRows("""
			SELECT seq, kcperid, gubun
			  FROM tb_e064
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND perid = :perid AND papercd = '101'
			 ORDER BY seq
			""", p);
		if (lines == null || lines.isEmpty()) throw new IllegalStateException("결재라인이 등록 되어 있지 않습니다!");
		return lines;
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
			UPDATE TB_AA009 SET appgubun = '', appdate = '', appperid = '', appnum = ''   -- PB wf_appcancel : 빈 글자
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND spdate = :spdate AND spnum = :spnum
			""", p);
		// ※ PB 버그 : wf_appcancel 은 spdate = appnum(사업자번호 없음) 으로 지워, 상신 때 저장한 PDF(키 끝에 사업자번호)가 지워지지 않고 남는다.
		//   웹은 앞부분 일치로 지운다 (남은 PDF 가 다음 상신 PDF 와 섞이지 않게 — 결정 2026-12-18 이전부터 유지)
		sqlRunner.execute("DELETE FROM TB_AA010PDF WHERE spdate LIKE :appnum + '%'", p);
	}

	// ───────────────────────── 첨부 ─────────────────────────

	/*
	 * 첨부 (PB 전표 머리 DW buttonclicked 'b_atch' → wf_attachfile / 저장 때 wf_filesave)
	 *  - PB 는 첨부 선택 · 삭제 · 저장 어디에서도 결재상태(appgubun)를 검사하지 않는다 → 상신 · 결재중 전표도 첨부를 바꿀 수 있다.
	 *    웹도 같다 (PB 와 동일, 2026-12-18 확인).
	 *  ※ PB 버그 [1] 첨부 삭제 키 불일치 : wf_filesave 는 'AJ' + spdate + spnum + spjangcd 로 저장하는데
	 *    wf_attachfile 삭제는 뒤에 사업자번호를 붙인 키로 지운다(S_KRU 제외) → DB 행은 안 지워지고 화면만 비워진다.
	 *    다음 저장 때 같은 키로 덮어쓰므로 새 첨부는 정상이지만, 삭제만 하고 끝내면 결재 화면에 옛 첨부가 그대로 보인다.
	 *    웹은 저장과 같은 키로 지워 실제로 삭제한다.
	 *  ※ PB 버그 [2] wf_filesave 의 /appkey 호출은 키 끝에 사업자번호가 없어 /appkey 가 형식 오류로 거절한다
	 *    (PB 는 응답 내용을 보지 않아 성공으로 처리). 웹은 NCP 에 직접 올린다.
	 */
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
