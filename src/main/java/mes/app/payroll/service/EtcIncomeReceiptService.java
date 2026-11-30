package mes.app.payroll.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 기타소득원천징수영수증 (원본 w_j4012 / d_j4012_list · d_j4012_preview(월별) · d_j4012_preview4(연간))
 * 기간 : 년간조회면 기준연 1.1 ~ 12.31, 아니면 기준연 1.1 ~ 기준연월 31일
 */
@Slf4j
@Service
public class EtcIncomeReceiptService {

	private static final String CLAFI = EtcIncomeEarnerService.CLAFI;   // '2' 기타소득

	@Autowired
	SqlRunner sqlRunner;

	private String custcd() {
		Map<String, Object> row = sqlRunner.getRow("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource().addValue("s", TenantContext.get()));
		return row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim();
	}

	private MapSqlParameterSource base() {
		return new MapSqlParameterSource().addValue("custcd", custcd()).addValue("clafi", CLAFI)
			.addValue("spjangcd", TenantContext.get());
	}

	/** 원본 ue_retrieve : 기준연월 확인과 기간 */
	public static String[] period(String acumy, String acumm, String yearly) {
		String y = acumy == null ? "" : acumy.replaceAll("[^0-9]", "");
		String m = acumm == null ? "" : acumm.replaceAll("[^0-9]", "");
		if (y.length() != 4) throw new IllegalArgumentException("기준연월을 입력하십시오.");
		if (m.length() != 2 || Integer.parseInt(m) < 1 || Integer.parseInt(m) > 12)
			throw new IllegalArgumentException("기준연월이 올바르지 않습니다.");
		return "1".equals(yearly) ? new String[]{y + "0101", y + "1231"} : new String[]{y + "0101", y + m + "31"};
	}

	/** 원본 d_j4012_list : 기간 안에 기타소득 지급이 있는 사람 */
	public List<Map<String, Object>> list(String acumy, String acumm, String yearly) {
		String[] p = period(acumy, acumm, yearly);
		return sqlRunner.getRows("""
			SELECT DISTINCT A.seq, A.comname, A.saupnum, A.pername, A.rnum
			  FROM TB_J3010 A
			  JOIN TB_J4011 B ON B.custcd = A.custcd AND B.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi AND B.paydate BETWEEN :fr AND :to
			 ORDER BY A.comname
			""", base().addValue("fr", p[0]).addValue("to", p[1]));
	}

	/** 원본 d_j4012_preview : 월별 (고른 사람 · 지급일 기간) */
	public List<Map<String, Object>> monthly(String seq, String acumy, String acumm, String yearly) {
		String[] p = period(acumy, acumm, yearly);
		return sqlRunner.getRows("""
			SELECT C.paybasic, C.paydate, C.paysum, C.usepay, C.taxrate, C.incotax, C.rtax, C.nttax, C.taxdel
			  FROM TB_J3010 A
			  JOIN TB_J4011 C ON C.custcd = A.custcd AND C.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi AND C.seq = :seq AND C.paydate BETWEEN :fr AND :to
			 ORDER BY C.paydate, C.paybasic
			""", base().addValue("seq", seq).addValue("fr", p[0]).addValue("to", p[1]));
	}

	/** 인쇄 자료 (원본 d_j4012_1_print 소득자 + ds_j4012_1 지급내역) : 소득자는 상호 · 성명 순, 지급은 지급일 순 */
	public List<Map<String, Object>> printRows(List<String> seqs, String acumy, String acumm, String yearly) {
		String[] p = period(acumy, acumm, yearly);
		if (seqs == null || seqs.isEmpty()) throw new IllegalArgumentException("선택된 자료가 없습니다.");
		return sqlRunner.getRows("""
			SELECT A.seq, A.saupnum, A.comname, A.resclafi, A.foreryn, A.rnum, A.forernum, A.pername,
			       A.comaddr1, A.comaddr2,
			       B.saupnum AS b_saupnum, B.compnm, B.prenm, B.corpnum, B.adresa, B.adresb,
			       C.paybasic, C.paydate, C.incclafi, C.paysum, C.usepay, C.taxrate, C.incotax, C.rtax, C.nttax
			  FROM TB_J3010 A
			  JOIN TB_XA012 B ON B.custcd = A.custcd AND B.spjangcd = :spjangcd
			  JOIN TB_J4011 C ON C.custcd = A.custcd AND C.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi AND A.seq IN (:seqs)
			   AND C.paydate BETWEEN :fr AND :to
			 ORDER BY A.comname, A.pername, A.seq, C.incclafi, C.paydate   -- 원본 ds_j4012_1 : 소득구분 → 지급일
			""", base().addValue("seqs", seqs).addValue("fr", p[0]).addValue("to", p[1]));
	}

	/** 원본 d_j4012_preview4 : 연간 (귀속연도별 합계, 기간 없음) */
	public List<Map<String, Object>> yearly(String seq) {
		return sqlRunner.getRows("""
			SELECT LEFT(C.paybasic, 4) AS paybasic,
			       SUM(ISNULL(C.paysum, 0)) AS paysum, SUM(ISNULL(C.usepay, 0)) AS usepay,
			       SUM(ISNULL(C.incotax, 0)) AS incotax, SUM(ISNULL(C.rtax, 0)) AS rtax,
			       SUM(ISNULL(C.nttax, 0)) AS nttax, SUM(ISNULL(C.taxdel, 0)) AS taxdel
			  FROM TB_J3010 A
			  JOIN TB_J4011 C ON C.custcd = A.custcd AND C.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi AND C.seq = :seq
			 GROUP BY LEFT(C.paybasic, 4)
			 ORDER BY LEFT(C.paybasic, 4)
			""", base().addValue("seq", seq));
	}
}
