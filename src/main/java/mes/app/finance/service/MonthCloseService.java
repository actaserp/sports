package mes.app.finance.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.*;

/**
 * 월마감처리 (원본 w_geolsan003 / d_geolsan003_head · _01 · _02, 테이블 tb_aa050)
 *  tb_aa050 : custcd · spjangcd · yyyymm · endyn(Y 마감 · N 해제) · endcnt(마감횟수)
 *  전표입력(SlipEntryService) 은 endyn = 'Y' 인 달의 전표 저장 · 삭제를 막는다.
 *
 *  화면 저장 (원본 ue_save)
 *   - 새 달 : 이미 있으면 막음(wf_chk_insert) · 차례대로(wf_chk_yyyymm) · 마감횟수 1
 *   - 고친 달 : 마감여부를 바꿔 Y 가 되면 마감횟수 + 1
 *   - wf_chk_endyn : 뒤 달이 마감(Y)돼 있으면 고칠 수 없음(새 달 제외) · Y 로 하려면 앞 달이 모두 Y
 *   - 해제(N) : 다음 해로 이월된 자료(tb_ab002 다음해 연도00 · iweol_gubun 02 · 금액 있음)가 있으면 막음
 *  일괄처리 (원본 cb_batch)
 *   - 기간에 자료가 하나도 없으면 wf_newinsert, 있으면 기간 안 달들을 Y / N 으로 (Y 면 마감횟수 + 1)
 *
 *  ※ 원본과 다른 점 ────────────────────────────────────────────────────────────
 *   · 한 달 삭제(ue_delete) 는 넣지 않았다. 일괄삭제는 사용자 결정(2026-12-17)으로 PB 처럼 넣음
 *   · 끝월 13 이상 · 시작월 > 끝월은 막았다 (아래 버그 [1] — 없는 달 202613 이 들어가는 것을 막음)
 *  ※ 원본 버그 (그대로 옮김) ───────────────────────────────────────────────────────
 *   [1] 일괄처리 끝월 검사 isdate(년도/01/끝월) : 끝월을 「일」 자리에 넣어 13 ~ 31 도 통과
 *   [2] wf_newinsert 는 마감구분(Y/N)과 상관없이 항상 endyn 'Y' · 마감횟수 1 로 넣는다
 *       → 기간이 비어 있을 때 N 으로 일괄처리해도 그 달들이 마감(Y)된다
 *   [3] 기간에 한 달이라도 자료가 있으면 wf_newinsert 를 건너뛴다 → 빠진 달은 만들어지지 않음
 *   [4] 이미 Y 인 달을 다시 Y 로 일괄처리해도 마감횟수가 또 오른다
 *   [5] 일괄처리는 wf_chk_endyn(차례대로) · 이월 자료 검사를 하지 않는다 → 화면 저장의 규칙을 건너뛸 수 있다
 *   [6] 화면 신규는 마감여부가 N 이어도 마감횟수 1
 *   [7] 저장 뒤 dw_1.retrieve 에 인자 4개(기간)를 넘기지만 목록 SQL 인자는 2개
 *  ────────────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Service
public class MonthCloseService {

	@Autowired
	SqlRunner sqlRunner;

	private static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
	private static long n(Object o) {
		if (o == null) return 0;
		if (o instanceof Number) return ((Number) o).longValue();
		try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return 0; }
	}

	private MapSqlParameterSource base() {
		String spjangcd = TenantContext.get();
		Map<String, Object> b = sqlRunner.getRows("SELECT custcd FROM tb_xa012 WHERE spjangcd = :s",
			new MapSqlParameterSource("s", spjangcd)).stream().findFirst().orElse(null);
		return new MapSqlParameterSource().addValue("custcd", b == null ? "" : s(b.get("custcd"))).addValue("spjangcd", spjangcd);
	}
	private long cnt(String sql, MapSqlParameterSource p) {
		Map<String, Object> r = sqlRunner.getRows(sql, p).stream().findFirst().orElse(null);
		return r == null ? 0 : n(r.get("cnt"));
	}
	private static boolean ym(String v) {
		if (v == null || !v.matches("\\d{6}")) return false;
		int m = Integer.parseInt(v.substring(4));
		return m >= 1 && m <= 12;
	}
	private static String rel(String yyyymm, int months) {
		return YearMonth.of(Integer.parseInt(yyyymm.substring(0, 4)), Integer.parseInt(yyyymm.substring(4))).plusMonths(months)
			.toString().replace("-", "");
	}

	/** d_geolsan003_01 : 최근 달부터 */
	public List<Map<String, Object>> list() {
		return sqlRunner.getRows("""
			SELECT yyyymm, endyn, endcnt FROM tb_aa050
			 WHERE custcd = :custcd AND spjangcd = :spjangcd
			 ORDER BY yyyymm DESC
			""", base());
	}

	/** ue_save (한 달) */
	@Transactional
	public void save(Map<String, Object> body) {
		MapSqlParameterSource p = base();
		String yyyymm = s(body.get("yyyymm")).replaceAll("[^0-9]", "");
		String endyn = s(body.get("endyn"));
		boolean isNew = "1".equals(s(body.get("_new"))) || Boolean.TRUE.equals(body.get("_new"));
		if (yyyymm.isEmpty()) throw new IllegalArgumentException("년월을 입력하세요");
		if (!ym(yyyymm)) throw new IllegalArgumentException("년월을 확인하세요");
		if (!"Y".equals(endyn) && !"N".equals(endyn)) throw new IllegalArgumentException("마감여부를 입력하세요");
		p.addValue("yyyymm", yyyymm).addValue("endyn", endyn);

		Map<String, Object> old = sqlRunner.getRows(
			"SELECT endyn, endcnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm", p)
			.stream().findFirst().orElse(null);
		long endcnt;
		if (isNew) {
			if (old != null) throw new IllegalStateException("이미 등록된 마감월입니다");          // dw_1.find · wf_chk_insert
			if (chkYyyymm(p, yyyymm) != 1) throw new IllegalStateException("마감월은 차례대로 입력되어야 합니다");
			endcnt = 1;                                                                         // 버그 [6]
		} else {
			if (old == null) throw new IllegalStateException("저장할 마감월이 없습니다. 다시 조회하세요.");
			endcnt = n(old.get("endcnt"));
			if (!endyn.equals(s(old.get("endyn"))) && "Y".equals(endyn)) endcnt++;              // 마감여부를 바꿔 Y 가 되면 + 1
		}
		chkEndyn(p, yyyymm, endyn, isNew);

		// 해제(N) : 다음 해로 이월된 자료가 있으면 막음
		String nyy = String.valueOf(Integer.parseInt(yyyymm.substring(0, 4)) + 1);
		if ("N".equals(endyn) && cnt("""
			SELECT COUNT(a.acccd) AS cnt FROM tb_ab002 a, tb_ac001 b
			 WHERE a.custcd = b.custcd AND a.acccd = b.acccd AND a.custcd = :custcd AND a.spjangcd = :spjangcd
			   AND a.yymm = :yymm AND ISNULL(a.dramt, 0) + ISNULL(a.cramt, 0) <> 0 AND a.iweol_gubun = '02'
			""", p.addValue("yymm", nyy + "00")) > 0)
			throw new IllegalStateException(yyyymm.substring(0, 4) + "년도에서 " + nyy + "년도로 이월된 자료가 있습니다. 이월 취소후 마감을 취소하세요");

		p.addValue("endcnt", endcnt);
		if (isNew) sqlRunner.execute("""
			INSERT INTO tb_aa050 (custcd, spjangcd, yyyymm, endyn, endcnt) VALUES (:custcd, :spjangcd, :yyyymm, :endyn, :endcnt)
			""", p);
		else sqlRunner.execute("""
			UPDATE tb_aa050 SET endyn = :endyn, endcnt = :endcnt WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :yyyymm
			""", p);
	}

	/** wf_chk_yyyymm : 1 이면 통과 */
	private int chkYyyymm(MapSqlParameterSource p, String yyyymm) {
		String base = "SELECT COUNT(custcd) AS cnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm ";
		// 뒤 달이 있으면 : 바로 다음 달이 있어야 (사이를 채우는 경우)
		if (cnt(base + "> :yyyymm", p) != 0) return cnt(base + "= :d", p.addValue("d", rel(yyyymm, 1))) != 0 ? 1 : 0;
		// 앞 달이 하나도 없으면 첫 달
		if (cnt(base + "< :yyyymm", p) == 0) return 1;
		// 전월이 있어야
		return cnt(base + "= :d", p.addValue("d", rel(yyyymm, -1))) != 0 ? 1 : 0;
	}

	/** wf_chk_endyn */
	private void chkEndyn(MapSqlParameterSource p, String yyyymm, String endyn, boolean isNew) {
		String base = "SELECT COUNT(1) AS cnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm ";
		if (cnt(base + "> :yyyymm AND endyn = 'Y'", p) != 0 && !isNew)
			throw new IllegalStateException("마감책크는 최근월부터 차례대로 해제할 수 있습니다");
		if ("Y".equals(endyn) && cnt(base + "< :yyyymm AND endyn <> 'Y'", p) != 0)
			throw new IllegalStateException("마감책크는 최이전월부터 차례대로 책크되어야 합니다");
	}

	/** cb_batch 일괄처리. 반환 : 처리한 달 수 */
	@Transactional
	public int batch(Map<String, Object> body) {
		String yn = s(body.get("yn")), yyyy = s(body.get("yyyy")), fmm = s(body.get("fmm")), tmm = s(body.get("tmm"));
		if (yn.isEmpty()) throw new IllegalArgumentException("Y:마감처리, N:마감해제를 선택하세요.");
		if (yyyy.isEmpty()) throw new IllegalArgumentException("년도를 입력하세요.");
		if (fmm.isEmpty()) throw new IllegalArgumentException("FROM월을 입력하세요.");
		if (tmm.isEmpty()) throw new IllegalArgumentException("TO월을 입력하세요.");
		if (!yyyy.matches("\\d{4}")) throw new IllegalArgumentException("년도를 확인하세요.");
		if (fmm.length() == 1) fmm = "0" + fmm;
		if (tmm.length() == 1) tmm = "0" + tmm;
		if (!ym(yyyy + fmm)) throw new IllegalArgumentException("FROM월을 확인하세요.");
		if (!ym(yyyy + tmm)) throw new IllegalArgumentException("TO월을 확인하세요.");            // 원본 버그 [1] 대신 막음
		if (fmm.compareTo(tmm) > 0) throw new IllegalArgumentException("FROM월이 TO월보다 큽니다.");

		MapSqlParameterSource p = base().addValue("fr", yyyy + fmm).addValue("to", yyyy + tmm);
		List<Map<String, Object>> rows = sqlRunner.getRows("""
			SELECT yyyymm, endyn, endcnt FROM tb_aa050
			 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm BETWEEN :fr AND :to
			""", p);
		if (rows.isEmpty()) {   // wf_newinsert : 버그 [2] 항상 Y · 1
			int k = 0;
			for (int m = Integer.parseInt(fmm); m <= Integer.parseInt(tmm); m++, k++)
				sqlRunner.execute("INSERT INTO tb_aa050 (custcd, spjangcd, yyyymm, endyn, endcnt) VALUES (:custcd, :spjangcd, :ym, 'Y', 1)",
					p.addValue("ym", yyyy + String.format("%02d", m)));
			return k;
		}
		for (Map<String, Object> r : rows) {   // 버그 [3] [4] [5]
			long c = n(r.get("endcnt"));
			if ("Y".equals(yn)) c++;
			int u = sqlRunner.execute("""
				UPDATE tb_aa050 SET endyn = :yn, endcnt = :c WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm = :ym
				""", p.addValue("yn", yn).addValue("c", c).addValue("ym", s(r.get("yyyymm"))));
			if (u == 0) throw new IllegalStateException("일괄처리중 오류가 발생하였습니다.");
		}
		return rows.size();
	}

	/** 일괄삭제 (원본 cb_일괄삭제) : 기간의 tb_aa050 줄 삭제. 원본처럼 마감구분도 골라야 한다. 반환 : 지운 달 수 */
	@Transactional
	public int batchDelete(Map<String, Object> body) {
		String yn = s(body.get("yn")), yyyy = s(body.get("yyyy")), fmm = s(body.get("fmm")), tmm = s(body.get("tmm"));
		if (yn.isEmpty()) throw new IllegalArgumentException("Y:마감처리, N:마감해제를 선택하세요.");
		if (yyyy.isEmpty()) throw new IllegalArgumentException("년도를 입력하세요.");
		if (fmm.isEmpty()) throw new IllegalArgumentException("FROM월을 입력하세요.");
		if (tmm.isEmpty()) throw new IllegalArgumentException("TO월을 입력하세요.");
		if (!yyyy.matches("\\d{4}")) throw new IllegalArgumentException("년도를 확인하세요.");
		if (fmm.length() == 1) fmm = "0" + fmm;
		if (tmm.length() == 1) tmm = "0" + tmm;
		if (!ym(yyyy + fmm)) throw new IllegalArgumentException("FROM월을 확인하세요.");
		if (!ym(yyyy + tmm)) throw new IllegalArgumentException("TO월을 확인하세요.");
		if (fmm.compareTo(tmm) > 0) throw new IllegalArgumentException("FROM월이 TO월보다 큽니다.");
		MapSqlParameterSource p = base().addValue("fr", yyyy + fmm).addValue("to", yyyy + tmm);
		if (cnt("SELECT COUNT(*) AS cnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm BETWEEN :fr AND :to", p) == 0)
			throw new IllegalStateException("자료가 없습니다.");
		// 원본 버그 : 이월 자료 · 마감 순서 검사 없이 지운다 (마감(Y)된 달도 지워져 전표 수정이 열린다)
		return sqlRunner.execute("DELETE FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm BETWEEN :fr AND :to", p);
	}

	/** 일괄처리 전 확인 문구용 : 기간에 자료가 있는지 */
	public long countRange(String yyyy, String fmm, String tmm) {
		return cnt("SELECT COUNT(*) AS cnt FROM tb_aa050 WHERE custcd = :custcd AND spjangcd = :spjangcd AND yyyymm BETWEEN :fr AND :to",
			base().addValue("fr", yyyy + fmm).addValue("to", yyyy + tmm));
	}
}
