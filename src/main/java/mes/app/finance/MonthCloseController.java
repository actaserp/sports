package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.MonthCloseService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

/** 월마감처리 (원본 w_geolsan003) — 한 달 삭제는 없음, 일괄삭제는 있음 */
@Slf4j
@RestController
@RequestMapping("/api/finance/month_close")
public class MonthCloseController {

	@Autowired
	MonthCloseService service;

	private AjaxResult run(Supplier<Object> f, String what) {
		AjaxResult r = new AjaxResult();
		try { r.data = f.get(); }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("월마감처리 " + what + " 오류", e); r.success = false; r.message = what + " 중 오류가 발생했습니다."; }
		return r;
	}

	@GetMapping("/list")
	public AjaxResult list() { return run(service::list, "조회"); }

	@GetMapping("/count")
	public AjaxResult count(@RequestParam String yyyy, @RequestParam String fmm, @RequestParam String tmm) {
		return run(() -> service.countRange(yyyy, fmm, tmm), "조회");
	}

	@PostMapping("/save")
	public AjaxResult save(@RequestBody Map<String, Object> body) { return run(() -> { service.save(body); return null; }, "저장"); }

	@PostMapping("/batch")
	public AjaxResult batch(@RequestBody Map<String, Object> body) { return run(() -> service.batch(body), "일괄처리"); }

	@PostMapping("/batch_delete")
	public AjaxResult batchDelete(@RequestBody Map<String, Object> body) { return run(() -> service.batchDelete(body), "일괄삭제"); }
}
