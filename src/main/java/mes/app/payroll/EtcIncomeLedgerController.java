package mes.app.payroll;

import lombok.extern.slf4j.Slf4j;
import mes.app.payroll.service.EtcIncomeLedgerService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.function.Supplier;

/** 기타소득 급여대장 (원본 w_j4013) */
@Slf4j
@RestController
@RequestMapping("/api/payroll/etcinc_ledger")
public class EtcIncomeLedgerController {

	@Autowired
	EtcIncomeLedgerService service;

	private AjaxResult run(Supplier<Object> fn) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = fn.get();
		} catch (IllegalArgumentException | IllegalStateException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("기타소득 급여대장 조회 오류", e);
			r.success = false; r.message = "조회 중 오류가 발생했습니다.";
		}
		return r;
	}

	@GetMapping("/paydates")
	public AjaxResult paydates() { return run(service::paydates); }

	@GetMapping("/read")
	public AjaxResult read(@RequestParam(required = false) String paydate) { return run(() -> service.list(paydate)); }
}
