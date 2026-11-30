package mes.app.payroll;

import lombok.extern.slf4j.Slf4j;
import mes.app.payroll.service.EtcIncomePayService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 기타소득급여등록 (원본 w_j4011) · 일괄입력 (원본 w_j4011_pop) */
@Slf4j
@RestController
@RequestMapping("/api/payroll/etcinc_pay")
public class EtcIncomePayController {

	@Autowired
	EtcIncomePayService service;

	private AjaxResult run(String what, Supplier<Object> fn) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = fn.get();
		} catch (IllegalArgumentException | IllegalStateException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("기타소득급여 {} 오류", what, e);
			r.success = false; r.message = what + " 중 오류가 발생했습니다.";
		}
		return r;
	}

	private static String s(Map<String, Object> b, String k) { return b.get(k) == null ? "" : String.valueOf(b.get(k)); }

	@GetMapping("/codes")
	public AjaxResult codes() { return run("조회", service::codes); }

	@GetMapping("/read")
	public AjaxResult read(@RequestParam String ym1, @RequestParam String ym2, @RequestParam(required = false) String pernm) {
		return run("조회", () -> service.list(ym1, ym2, pernm));
	}

	@GetMapping("/totals")
	public AjaxResult totals(@RequestParam String ym1, @RequestParam String ym2) { return run("조회", () -> service.totals(ym1, ym2)); }

	@GetMapping("/history")
	public AjaxResult history(@RequestParam String seq, @RequestParam String ym1, @RequestParam String ym2) {
		return run("조회", () -> service.history(seq, ym1, ym2));
	}

	@GetMapping("/one")
	public AjaxResult one(@RequestParam String seq, @RequestParam String paybasic, @RequestParam String paydate) {
		return run("조회", () -> service.one(seq, paybasic, paydate));
	}

	@GetMapping("/excel")
	public AjaxResult excel(@RequestParam String ym1, @RequestParam String ym2) { return run("조회", () -> service.excelSum(ym1, ym2)); }

	@SuppressWarnings("unchecked")
	@PostMapping("/save")
	public AjaxResult save(@RequestBody Map<String, Object> b) {
		return run("저장", () -> { service.save((Map<String, Object>) b.get("row"), (Map<String, Object>) b.get("org")); return null; });
	}

	@PostMapping("/delete")
	public AjaxResult delete(@RequestBody Map<String, Object> b) { return run("삭제", () -> { service.delete(b); return null; }); }

	// ── 팝업 ─────────────────────────────

	@GetMapping("/pop/paydates")
	public AjaxResult paydates() { return run("조회", service::paydates); }

	@GetMapping("/pop/read")
	public AjaxResult popRead(@RequestParam String paydate) { return run("조회", () -> service.popList(paydate)); }

	@GetMapping("/pop/earners")
	public AjaxResult earners() { return run("조회", service::earners); }

	@SuppressWarnings("unchecked")
	@PostMapping("/pop/save")
	public AjaxResult popSave(@RequestBody Map<String, Object> b) {
		return run("저장", () -> service.saveBatch((List<Map<String, Object>>) b.get("rows"), (List<Map<String, Object>>) b.get("deleted")));
	}

	@PostMapping("/pop/deleteAll")
	public AjaxResult deleteAll(@RequestBody Map<String, Object> b) {
		return run("삭제", () -> service.deleteAll(s(b, "paybasic"), s(b, "paydate")));
	}

	@GetMapping("/pop/copy/check")
	public AjaxResult copyCheck(@RequestParam String srcPaydate, @RequestParam String paybasic, @RequestParam String paydate) {
		return run("조회", () -> service.copyCheck(srcPaydate, paybasic, paydate));
	}

	@PostMapping("/pop/copy")
	public AjaxResult copy(@RequestBody Map<String, Object> b) {
		return run("복사", () -> service.copy(s(b, "srcPaydate"), s(b, "srcPaybasic"), s(b, "paybasic"), s(b, "paydate"),
			Boolean.TRUE.equals(b.get("replace"))));
	}
}
