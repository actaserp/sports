package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.AccountDetailService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** 재무상태표 계정별 상세내역 (원본 w_book20_pop2) */
@Slf4j
@RestController
@RequestMapping("/api/finance/acc_detail")
public class AccountDetailController {

	@Autowired
	AccountDetailService service;

	@GetMapping("/read")
	public AjaxResult read(@RequestParam(required = false) String indate, @RequestParam String frdate, @RequestParam String todate,
	                       @RequestParam String acccd, @RequestParam(required = false) String mssec,
	                       @RequestParam(required = false) String busipur, @RequestParam(required = false) String src,
	                       @RequestParam(required = false) String it1cd, @RequestParam(required = false) String tiosec) {
		AjaxResult r = new AjaxResult();
		try {
			r.data = service.list(indate, frdate, todate, acccd, mssec, busipur, src, it1cd, tiosec);
		} catch (IllegalArgumentException e) {
			r.success = false; r.message = e.getMessage();
		} catch (Exception e) {
			log.error("계정별 상세내역 조회 오류", e);
			r.success = false; r.message = "조회 중 오류가 발생했습니다.";
		}
		return r;
	}
}
