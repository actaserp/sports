package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.CarryOverService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

/** 이월자료생성 (원본 w_geolsan004) */
@Slf4j
@RestController
@RequestMapping("/api/finance/carry_over")
public class CarryOverController {

	@Autowired
	CarryOverService service;

	private AjaxResult run(Supplier<Object> f, String what) {
		AjaxResult r = new AjaxResult();
		try { r.data = f.get(); }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("이월자료생성 " + what + " 오류", e); r.success = false; r.message = what + " 중 오류가 발생했습니다."; }
		return r;
	}

	@GetMapping("/list")
	public AjaxResult list(@RequestParam String fyy, @RequestParam(required = false) String flag) { return run(() -> service.list(fyy, flag), "조회"); }

	@GetMapping("/status")
	public AjaxResult status(@RequestParam String fyy) { return run(() -> service.status(fyy), "이월 상태 조회"); }

	@PostMapping("/create")
	public AjaxResult create(@RequestBody Map<String, Object> body) { return run(() -> service.create(body), "이월생성"); }

	@PostMapping("/cancel")
	public AjaxResult cancel(@RequestBody Map<String, Object> body) { return run(() -> service.cancel(body), "이월취소"); }

	@PostMapping("/save")
	public AjaxResult save(@RequestBody Map<String, Object> body) { return run(() -> { service.saveBusi(body); return null; }, "저장"); }

	@PostMapping("/save_mok")
	public AjaxResult saveMok(@RequestBody Map<String, Object> body) { return run(() -> service.saveMok(body), "저장"); }
}
