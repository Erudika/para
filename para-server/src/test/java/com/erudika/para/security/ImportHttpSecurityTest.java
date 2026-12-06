package com.erudika.para.security;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.erudika.para.core.App;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.rest.Signer;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.server.rest.Api1;
import com.erudika.para.server.security.SecurityConfig;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Collections;
import java.util.EnumSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = ImportHttpSecurityTest.TestConfig.class)
class ImportHttpSecurityTest {

	@Autowired private WebApplicationContext context;
	private MockMvc mvc;
	private DAO previous;
	private Path stagingDir;

	@BeforeEach
	void setUp() throws Exception {
		stagingDir = Files.createTempDirectory("para-import-http-");
		Files.setPosixFilePermissions(stagingDir, EnumSet.of(
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
		System.setProperty("para.import_staging_dir", stagingDir.toString());
		previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read("app:import-test")).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
	}

	@AfterEach
	void tearDown() {
		System.clearProperty("para.import_staging_dir");
		CoreUtils.getInstance().setDao(previous);
	}

	@Test
	void authenticatedImportRejectsBadZipAndCleansManagedStaging() throws Exception {
		byte[] archive = zip("[]");
		byte[] bad = java.util.Arrays.copyOf(archive, archive.length - 22);
		mvc.perform(signedPut(bad)).andExpect(status().isBadRequest());
		assertManagedStagingEmpty();
	}

	@Test
	void oversizedArchiveIsRejectedAndStagingIsCleaned() throws Exception {
		System.setProperty("para.import_max_compressed_bytes", "10");
		try {
			mvc.perform(signedPut(zip("[]"))).andExpect(status().isPayloadTooLarge());
			assertManagedStagingEmpty();
		} finally {
			System.clearProperty("para.import_max_compressed_bytes");
		}
	}

	@Test
	void authenticatedValidImportSucceedsThroughSecurityStack() throws Exception {
		mvc.perform(signedPut(zip("[]"))).andExpect(status().isOk());
		assertManagedStagingEmpty();
	}

	private MockHttpServletRequestBuilder signedPut(byte[] body) throws Exception {
		MockHttpServletRequestBuilder mvcRequest = put("/v1/_import")
				.content(body)
				.contentType("application/zip")
				.with(r -> { r.setServletPath("/v1/_import"); return r; });
		new Signer().sign("PUT", "http://localhost", "/v1/_import", Collections.emptyMap(),
				Collections.emptyMap(), new ByteArrayInputStream(body), "import-test", "test-secret")
				.forEach(mvcRequest::header);
		return mvcRequest;
	}

	private void assertManagedStagingEmpty() throws Exception {
		Path managed = stagingDir.resolve("para-import-staging").resolve("managed-v1");
		if (Files.exists(managed)) {
			try (Stream<Path> files = Files.list(managed)) {
				java.util.List<String> names = files.map(p -> p.getFileName().toString()).sorted().toList();
				org.junit.jupiter.api.Assertions.assertTrue(
						names.stream().allMatch(n -> n.equals(".para-import.lock") || n.equals(".para-import-owned-v1")),
						"leftover staged files: " + names);
			}
		}
	}

	private static byte[] zip(String json) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("backup.json"));
			zip.write(json.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	@Configuration
	@EnableWebMvc
	@Import(SecurityConfig.class)
	static class TestConfig {
		@Bean
		TestController testController() {
			return new TestController();
		}
	}

	@RestController
	static class TestController {
		@PutMapping("/v1/_import")
		ResponseEntity<?> doImport(HttpServletRequest request) {
			App app = (App) CoreUtils.getInstance().getDao().read("app:import-test");
			return new Api1().restoreHandler(app, "backup.zip", request);
		}
	}
}
