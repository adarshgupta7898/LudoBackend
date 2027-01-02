package com.ludo.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LudoBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(LudoBackendApplication.class, args);
	}

}
