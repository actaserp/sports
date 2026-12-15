package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.TrialBalanceService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** 합계잔액시산표 (원본 w_book22) */
@Slf4j
@RestController
@RequestMapping("/api/finance/trial_balance")
public class TrialBalanceController {

	@Autowired
	TrialBalanceService service;

	@GetMapping("/read")
	public AjaxResult read(@RequestParam String ntodate, @RequestParam(required = false) String flag) {
		AjaxResult r = new AjaxResult();
		try { r.data = service.read(ntodate, flag); }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("합계잔액시산표 조회 오류", e); r.success = false; r.message = "조회 중 오류가 발생했습니다."; }
		return r;
	}
}
