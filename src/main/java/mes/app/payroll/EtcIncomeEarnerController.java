package mes.app.payroll;

import lombok.extern.slf4j.Slf4j;
import mes.app.payroll.service.EtcIncomeEarnerService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

/** 기타소득자등록 (원본 w_j4010) */
@Slf4j
@RestController
@RequestMapping("/api/payroll/etcinc_earner")
public class EtcIncomeEarnerController {

	@Autowired
	EtcIncomeEarnerService service;

	private AjaxResult run(String what, Supplier<Object> fn) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = fn.get();
		} catch (IllegalArgumentException | IllegalStateException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("기타소득자 {} 오류", what, e);
			r.success = false; r.message = what + " 중 오류가 발생했습니다.";
		}
		return r;
	}

	@GetMapping("/codes")
	public AjaxResult codes() { return run("조회", service::codes); }

	@GetMapping("/read")
	public AjaxResult read(@RequestParam(required = false) String pernm,
	                       @RequestParam(required = false) String rnum,
	                       @RequestParam(required = false) String conyn) {
		return run("조회", () -> service.list(pernm, rnum, conyn));
	}

	@SuppressWarnings("unchecked")
	@PostMapping("/save")
	public AjaxResult save(@RequestBody Map<String, Object> body) {
		Object force = body.get("force");
		return run("저장", () -> service.save((Map<String, Object>) body.get("row"), force == null ? null : String.valueOf(force)));
	}

	@PostMapping("/delete")
	public AjaxResult delete(@RequestBody Map<String, Object> body) {
		return run("삭제", () -> {
			service.delete(body.get("seq") == null ? null : String.valueOf(body.get("seq")),
				body.get("comname") == null ? null : String.valueOf(body.get("comname")));
			return null;
		});
	}
}
