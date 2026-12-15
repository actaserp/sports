package mes.app.finance;

import lombok.extern.slf4j.Slf4j;
import mes.app.finance.service.RetainedEarningsService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 이익잉여금처분계산서 (원본 w_geolsan005) */
@Slf4j
@RestController
@RequestMapping("/api/finance/retained_earnings")
public class RetainedEarningsController {

	@Autowired
	RetainedEarningsService service;

	@GetMapping("/terms")
	public AjaxResult terms() {
		AjaxResult r = new AjaxResult();
		try { r.data = service.terms(); }
		catch (Exception e) { log.error("이익잉여금처분계산서 기수 조회 오류", e); r.success = false; r.message = "기수를 불러오지 못했습니다."; }
		return r;
	}

	@GetMapping("/read")
	public AjaxResult read(@RequestParam String term, @RequestParam(required = false) String renew) {
		AjaxResult r = new AjaxResult();
		try { r.data = service.read(term, "1".equals(renew)); }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("이익잉여금처분계산서 조회 오류", e); r.success = false; r.message = "조회 중 오류가 발생했습니다."; }
		return r;
	}

	@PostMapping("/save")
	public AjaxResult save(@RequestBody Map<String, Object> body) {
		AjaxResult r = new AjaxResult();
		try { service.save(body); r.message = "저장되었습니다."; }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("이익잉여금처분계산서 저장 오류", e); r.success = false; r.message = "저장 중 오류가 발생했습니다."; }
		return r;
	}

	/* ── 결산 전표처리 팝업 (원본 w_geolsan005_npop) ── */
	@GetMapping("/closing/read")
	public AjaxResult closingRead(@RequestParam String term, @RequestParam(required = false) String renew) {
		AjaxResult r = new AjaxResult();
		try { r.data = service.closingRead(term, "1".equals(renew)); }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("결산 처분 내역 조회 오류", e); r.success = false; r.message = "조회 중 오류가 발생했습니다."; }
		return r;
	}

	@PostMapping("/closing/save")
	public AjaxResult closingSave(@RequestBody Map<String, Object> body) {
		AjaxResult r = new AjaxResult();
		try { service.closingSave(body); r.message = "저장되었습니다."; }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("결산 처분 내역 저장 오류", e); r.success = false; r.message = "저장 중 오류가 발생했습니다."; }
		return r;
	}

	@PostMapping("/closing/delete")
	public AjaxResult closingDelete(@RequestBody Map<String, Object> body) {
		AjaxResult r = new AjaxResult();
		try { service.closingDelete(body); r.message = "삭제되었습니다."; }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("결산 처분 내역 삭제 오류", e); r.success = false; r.message = "삭제 중 오류가 발생했습니다."; }
		return r;
	}

	@PostMapping("/closing/slip")
	public AjaxResult closingSlip(@RequestBody Map<String, Object> body) {
		AjaxResult r = new AjaxResult();
		try { r.data = service.closingSlip(body); r.message = "전표처리가 완료되었습니다."; }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("결산 전표처리 오류", e); r.success = false; r.message = "전표처리 중 오류가 발생했습니다. 아무것도 저장되지 않았습니다."; }
		return r;
	}

	@PostMapping("/closing/cancel")
	public AjaxResult closingCancel(@RequestBody Map<String, Object> body) {
		AjaxResult r = new AjaxResult();
		try { r.data = service.closingCancel(body); r.message = "전표가 삭제되었습니다."; }
		catch (IllegalArgumentException | IllegalStateException e) { r.success = false; r.message = e.getMessage(); }
		catch (Exception e) { log.error("결산 전표취소 오류", e); r.success = false; r.message = "전표취소 중 오류가 발생했습니다. 아무것도 바뀌지 않았습니다."; }
		return r;
	}
}
