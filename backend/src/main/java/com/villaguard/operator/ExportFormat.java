package com.villaguard.operator;

import java.util.Locale;

import com.villaguard.common.error.ApiException;

/** 내보내기 ZIP 안 메타데이터 형식 (openapi exportVerdicts format: json | csv, 기본 json) */
public enum ExportFormat {

	JSON("events.json"),

	CSV("events.csv");

	private final String fileName;

	ExportFormat(String fileName) {
		this.fileName = fileName;
	}

	public String fileName() {
		return this.fileName;
	}

	/** 쿼리 값(json, csv) → 형식. 그 밖의 값은 400(errors[].field = format) */
	static ExportFormat parse(String value) {
		return switch (value.toLowerCase(Locale.ROOT)) {
			case "json" -> JSON;
			case "csv" -> CSV;
			default -> throw ApiException.invalid("format", "json 또는 csv여야 해요.");
		};
	}

}
