/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * For issues and patches go to: https://github.com/erudika
 */

package com.erudika.para.server.controllers;

import com.erudika.para.core.utils.Para;
import com.erudika.para.server.pages.SigninPage;
import com.erudika.para.server.rest.GenericExceptionMapper;
import jakarta.annotation.Nullable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * A controller that handles the signin page.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
@Controller
@ConditionalOnMissingBean(SigninPage.class)
public class SigninController {

	private final SigninPage page;

	/**
	 * Creates the sign-in page controller.
	 * @param page page to render outside production, or {@code null} for an empty HTML body
	 */
	public SigninController(@Nullable SigninPage page) {
		this.page = page;
	}

	/**
	 * Handles GET requests for the signin page.
	 * @param req request
	 * @param res response
	 * @param model model
	 * @return response
	 */
	@GetMapping("/signin")
	public ResponseEntity<?> get(HttpServletRequest req, HttpServletResponse res, Model model) {
		model.addAttribute("title", "Protected resource");
		model.addAttribute("message", "authentication required");
		model.addAttribute("landing", false);

		if (Para.getConfig().inProduction()) {
			return GenericExceptionMapper.getExceptionResponse(HttpStatus.UNAUTHORIZED.value(), "Not found");
		} else {
			return ResponseEntity.
					status(HttpStatus.UNAUTHORIZED).
					contentType(MediaType.TEXT_HTML).
					body(page == null ? "" : page.getHTML(model.asMap()));
		}
	}
}
