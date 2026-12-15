package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.IncomeTotalService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** 통합손익계산서 (원본 w_book21) */
@Slf4j
@RestController
@RequestMapping("/api/finance/income_total")
public class IncomeTotalController {

	@Autowired
	IncomeTotalService service;

	@GetMapping("/read")
	public AjaxResult read(@RequestParam String nfrdate, @RequestParam String ntodate,
	                       @RequestParam String bfrdate, @RequestParam String btodate,
	                       @RequestParam(required = false) String monchk, @RequestParam(required = false) String vatflag) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = service.read(nfrdate, ntodate, bfrdate, btodate, monchk, vatflag);
		} catch (IllegalArgumentException | IllegalStateException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("통합손익계산서 조회 오류", e);
			r.success = false; r.message = "조회 중 오류가 발생했습니다.";
		}
		return r;
	}
}
