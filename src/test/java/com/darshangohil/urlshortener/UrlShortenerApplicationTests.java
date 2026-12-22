package com.darshangohil.urlshortener;

import com.darshangohil.urlshortener.support.TestcontainersConfiguration;
import org.springframework.context.annotation.Import;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class UrlShortenerApplicationTests {

	@Test
	void contextLoads() {
	}

}
