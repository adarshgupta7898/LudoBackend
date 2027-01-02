package com.ludo.backend.engine;

public enum BoardColor {
	RED(0),
	BLUE(13),
	YELLOW(26),
	GREEN(39);

	private final int startIndex;

	BoardColor(int startIndex) {
		this.startIndex = startIndex;
	}

	public int startIndex() {
		return startIndex;
	}
}
