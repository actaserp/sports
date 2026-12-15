package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.BalanceTotalService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** 통합재무상태표 (원본 w_book20) */
@Slf4j
@RestController
@RequestMapping("/api/finance/balance_total")
public class BalanceTotalController {

	@Autowired
	BalanceTotalService service;

	@GetMapping("/read")
	public AjaxResult read(@RequestParam String ntodate, @RequestParam String btodate) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = service.read(ntodate, btodate);
		} catch (IllegalArgumentException | IllegalStateException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("통합재무상태표 조회 오류", e);
			r.success = false; r.message = "조회 중 오류가 발생했습니다.";
		}
		return r;
	}
}
