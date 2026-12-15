package mes.app.finance.service;

import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 재무상태표 계정별 상세내역 (원본 w_book20_pop2 / d_book01)
 *  재무상태표에서 줄을 두 번 누르면 연다. 기초(yymmdd 00000000) = 기초잔액 + 1/1 ~ 시작일 전 전표, 그다음 기간 전표.
 *  재원구분(mssec)은 앞부분 일치. 사업구분(busipur)은 원본 SQL 에 조건이 없어 PB 에서는 걸러지지 않았다 →
 *  웹은 고르면 전표 머리(TB_AA009.busipur)로 거르고, 「전체」면 PB 와 같다.
 *  세입/세출(tiosec, 원본 d_book24_cdt flag : 1 세입 · 2 세출 · 3 대체)도 원본 조회 인자에 없어 PB 에서는 걸러지지 않는다 → 웹은 고르면 거른다.
 */
@Service
public class AccountDetailService {

	@Autowired
	SqlRunner sqlRunner;

	private static String d(String v) { return v == null ? "" : v.replaceAll("[^0-9]", ""); }

	/**
	 * 같은 전표 안 순서 : 전표 순번(spseq). 순번이 비어 있는 줄(입력 오류 자료, 예 2026-04-10 / 0028 첫 줄)은
	 * PB 화면처럼 맨 뒤로. ('' 이나 NULL 을 그냥 정렬하면 맨 앞에 와서 PB 와 순서가 달라진다)
	 */
	private static final String SEQ = "CASE WHEN LTRIM(RTRIM(ISNULL(CAST(A.spseq AS varchar(10)), ''))) IN ('', '0') THEN 1 ELSE 0 END, A.spseq";

	public List<Map<String, Object>> list(String indate, String frdate, String todate, String acccd, String mssec, String busipur, String src) {
		return list(indate, frdate, todate, acccd, mssec, busipur, src, null);
	}

	/**
	 * it1cd 가 있으면 원본 d_book22_pop04 (합계잔액시산표 → 항별 합계 → 항 상세) :
	 *  기간 이전 · 기간 전표만 그 항으로 거른다. 기초(TB_AB001)는 항이 없어 계정 전체 기초가 그대로 들어간다 (원본 그대로).
	 *  기간 이전 전표는 VW_X0003 에 있는 항만 (원본 조인 그대로).
	 */
	public List<Map<String, Object>> list(String indate, String frdate, String todate, String acccd, String mssec, String busipur, String src, String it1cd) {
		return list(indate, frdate, todate, acccd, mssec, busipur, src, it1cd, null);
	}

	public List<Map<String, Object>> list(String indate, String frdate, String todate, String acccd, String mssec, String busipur, String src, String it1cd, String tiosec) {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRow("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s", new MapSqlParameterSource("s", spjangcd));
		String custcd = b == null || b.get("custcd") == null ? "" : String.valueOf(b.get("custcd")).trim();
		String fr = d(frdate), to = d(todate);
		if (fr.length() != 8 || to.length() != 8) throw new IllegalArgumentException("기준일자를 입력하세요.");
		if (acccd == null || acccd.isBlank()) throw new IllegalArgumentException("계정이 없습니다.");
		String in = d(indate);
		if (in.length() != 8) in = fr.substring(0, 4) + "0000";

		MapSqlParameterSource p = new MapSqlParameterSource()
			.addValue("custcd", custcd).addValue("spjangcd", spjangcd)
			.addValue("indate", in).addValue("frdate", fr).addValue("todate", to)
			.addValue("acccd", acccd.trim())
			.addValue("mssec", mssec == null ? "" : mssec.trim())
			.addValue("busipur", busipur == null ? "" : busipur.trim())
			.addValue("tiosec", tiosec == null ? "" : tiosec.trim())
			.addValue("it1cd", it1cd == null ? "" : it1cd.trim());

		// 기초 : 재무상태표(w_book20_pop2 · d_book01)는 TB_AB001 yymmdd = 연도0000,
		//        손익계산서(w_book21_pop01 · d_book20_pop)는 TB_AB002 yymm = 연도00
		// 손익상세전표 (원본 w_book21_pop01 의 d_book21_pop01 · 02 · 03) : acccd 자리에 1 수입 / 2 비용 / 3 전체
		String grp = "pl".equals(src) && ("1".equals(acccd.trim()) || "2".equals(acccd.trim()) || "3".equals(acccd.trim())) ? acccd.trim() : "";
		String acc = switch (grp) {
			case "1" -> "B.dcpl = '2' AND (LEFT(B.acccd,1) = '5' OR LEFT(B.acccd,2) = '81')";
			case "2" -> "B.dcpl = '2' AND (LEFT(B.acccd,1) = '7' OR LEFT(B.acccd,2) IN ('83', '85'))";
			case "3" -> "B.dcpl = '2' AND LEFT(B.acccd,1) IN ('5', '7', '8')";
			default -> "B.acccd = :acccd";
		};
		String opening = !grp.isEmpty()
			? "FROM TB_AB001 A JOIN TB_AC001 B ON B.custcd = A.custcd AND B.acccd = A.acccd WHERE A.yymmdd = :indate AND"
			: "pl".equals(src)
			? "FROM TB_AB002 A JOIN TB_AC001 B ON B.custcd = A.custcd AND B.acccd = A.acccd WHERE A.yymm = LEFT(:indate, 6) AND"
			: "FROM TB_AB001 A JOIN TB_AC001 B ON B.custcd = A.custcd AND B.acccd = A.acccd WHERE A.yymmdd = :indate AND";
		return sqlRunner.getRows("""
			SELECT A.* FROM (
			  SELECT '00000000' AS yymmdd, '0000' AS spnum, A.acccd, B.accnm, '' AS it1cd, '' AS it1nm, '' AS it2cd, '' AS it2nm,
			         B.drcr, '' AS section, A.dramt, A.cramt, '' AS subject, '' AS summy, '' AS mssec, '' AS banknm, '' AS accnum, 0 AS spseq, '' AS cltnm
			    {OPENING} B.spyn = '1' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
			     AND {ACC} AND NOT (A.dramt = 0 AND A.cramt = 0)
			  UNION ALL
			  SELECT '00000000', '0000', A.acccd, B.accnm, '', '', '', '', B.drcr, C.tiosec, A.dramt, A.cramt, '', '', '', '', '', 0, ''
			    FROM TB_AA010 A
			    JOIN TB_AC001 B ON B.custcd = A.custcd AND B.acccd = A.acccd
			    JOIN TB_AA009 C ON C.custcd = A.custcd AND C.spjangcd = A.spjangcd AND C.spdate = A.spdate AND C.spnum = A.spnum
			    JOIN VW_X0003 D ON D.it1cd = A.it1cd AND D.tiosec = C.tiosec
			   WHERE B.spyn = '1' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
			     AND A.spdate > :indate + '00' AND A.spdate < :frdate AND {ACC} {IT1P}
			     AND NOT (A.dramt = 0 AND A.cramt = 0) AND A.mssec LIKE :mssec + '%'
			     AND (:busipur = '' OR C.busipur = :busipur) AND (:tiosec = '' OR C.tiosec = :tiosec)
			  UNION ALL
			  SELECT A.spdate, A.spnum, A.acccd, B.accnm, A.it1cd,
			         (SELECT TOP 1 it1nm FROM vw_x0003 WHERE it1cd = A.it1cd AND tiosec = C.tiosec),
			         A.it2cd,
			         (SELECT TOP 1 it2nm FROM TB_X0004 WHERE it2cd = A.it2cd AND tiosec = C.tiosec),
			         B.drcr, A.tiosec, A.dramt, A.cramt, C.subject, A.summy, A.mssec,
			         (SELECT TOP 1 banknm FROM tb_aa040 WHERE custcd = A.custcd AND spjangcd = A.spjangcd AND bank + bankcd = A.bankcd),
			         (SELECT TOP 1 accnum FROM tb_aa040 WHERE custcd = A.custcd AND spjangcd = A.spjangcd AND bank + bankcd = A.bankcd),
			         A.spseq,
			         (SELECT TOP 1 cltnm FROM tb_xclient WHERE cltcd = A.cltcd)   /* d_book22_pop 거래처 */
			    FROM TB_AA010 A
			    JOIN TB_AC001 B ON B.custcd = A.custcd AND B.acccd = A.acccd
			    JOIN TB_AA009 C ON C.custcd = A.custcd AND C.spjangcd = A.spjangcd AND C.spdate = A.spdate AND C.spnum = A.spnum
			   WHERE B.spyn = '1' AND A.custcd = :custcd AND A.spjangcd = :spjangcd
			     AND A.spdate BETWEEN :frdate AND :todate AND NOT (A.dramt = 0 AND A.cramt = 0)
			     AND {ACC} {IT1} AND A.mssec LIKE :mssec + '%'
			     AND (:busipur = '' OR C.busipur = :busipur) AND (:tiosec = '' OR C.tiosec = :tiosec)
			) A
			ORDER BY {ORDER}
			""".replace("{OPENING}", opening).replace("{ACC}", acc)
			     .replace("{IT1P}", it1cd == null ? "" : "AND A.it1cd = :it1cd")
			     .replace("{IT1}", it1cd == null ? "" : "AND A.it1cd = :it1cd")
			     .replace("{ORDER}", grp.isEmpty() ? "A.yymmdd, A.spnum, A.acccd, A.it1cd, A.it2cd, " + SEQ : "A.acccd, A.yymmdd, A.spnum, A.it1cd, A.it2cd, " + SEQ   /* d_book20_pop Sort : yymmdd, spnum, acccd, it1cd, it2cd */), p);
	}
}
