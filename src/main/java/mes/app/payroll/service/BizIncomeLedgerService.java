package mes.app.payroll.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 사업소득 급여대장 (원본 w_j3014 / d_j3014_preview) : 지급일 하나로 조회 */
@Slf4j
@Service
public class BizIncomeLedgerService {

	private static final String CLAFI = BizIncomeEarnerService.CLAFI;   // '1' 사업소득

	@Autowired
	SqlRunner sqlRunner;

	private Map<String, String> biz() {
		Map<String, Object> row = sqlRunner.getRow("SELECT custcd, spjangnm FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource().addValue("s", TenantContext.get()));
		Map<String, String> m = new HashMap<>();
		m.put("custcd", row == null || row.get("custcd") == null ? "" : String.valueOf(row.get("custcd")).trim());
		m.put("spjangnm", row == null || row.get("spjangnm") == null ? "" : String.valueOf(row.get("spjangnm")).trim());
		return m;
	}

	private static String digits(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }

	/** 지급일 드롭다운 — 등록된 지급일, 최근 순 */
	public Map<String, Object> paydates() {
		Map<String, String> b = biz();
		Map<String, Object> m = new HashMap<>();
		m.put("list", sqlRunner.getRows(
			"SELECT DISTINCT paydate FROM TB_J3011 WHERE custcd = :custcd AND ISNULL(paydate, '') <> '' ORDER BY paydate DESC",
			new MapSqlParameterSource().addValue("custcd", b.get("custcd"))));
		m.put("spjangnm", b.get("spjangnm"));
		return m;
	}

	/** 원본 d_j3014_preview */
	public List<Map<String, Object>> list(String paydate) {
		String pd = digits(paydate);
		if (pd.isEmpty()) throw new IllegalArgumentException("지급일을 입력하십시오.");
		return sqlRunner.getRows("""
			SELECT A.seq, A.comname, A.pername, A.saupnum, A.rnum, A.forernum, A.foreryn, A.resclafi,
			       B.compnm, C.paybasic, C.paydate, C.payclafi, C.paysum, C.taxrate, C.incotax, C.rtax, C.chagamt
			  FROM TB_J3010 A
			  JOIN TB_XA012 B ON B.custcd = A.custcd AND B.spjangcd = :spjangcd
			  JOIN TB_J3011 C ON C.custcd = A.custcd AND C.seq = A.seq
			 WHERE A.custcd = :custcd AND A.clafi = :clafi AND C.paydate = :pd
			 ORDER BY A.comname, C.paybasic, C.payclafi
			""", new MapSqlParameterSource().addValue("custcd", biz().get("custcd")).addValue("clafi", CLAFI)
			.addValue("spjangcd", TenantContext.get()).addValue("pd", pd));
	}
}
