// A small embedded list of passwords that are long enough to pass the length rule but are still among the first
// guesses of any cracking dictionary. Compared case-insensitively. Short common passwords are already rejected by the
// 12-character minimum, so the list only needs the long ones (plus the shapes checked in password.ts).
export const COMMON_PASSWORDS = new Set([
	"123456789012", "1234567890123", "12345678901234", "123456789123", "1234567891011", "123123123123", "111111111111",
	"000000000000", "121212121212", "112233445566", "123321123321", "987654321098", "098765432109", "147258369147",
	"qwertyuiopas", "qwertyuiopasdf", "qwertyuiop123", "qwerty123456", "qwerty1234567", "qwertyqwerty", "qwerty12345678",
	"asdfghjklqwe", "asdfasdfasdf", "zxcvbnmasdfg", "1q2w3e4r5t6y", "1q2w3e4r5t6y7u", "q1w2e3r4t5y6", "1qaz2wsx3edc",
	"1qaz2wsx3edc4rfv", "qazwsxedcrfv", "zaq12wsxcde3", "zaq1zaq1zaq1", "aaaaaaaaaaaa", "abcdefghijkl", "abcdefghijklm",
	"abc123abc123", "abcd1234abcd", "abcdabcdabcd", "password1234", "password12345", "password123456", "passwordpassword",
	"password1234!", "password123!", "password@123", "password1!", "passw0rd1234", "p@ssw0rd1234", "p@ssword1234",
	"mypassword123", "mypassword1234", "newpassword123", "changeme1234", "changemenow!", "letmein12345", "letmeinletmein",
	"welcome12345", "welcome123456", "welcome@1234", "welcometothejungle", "iloveyou1234", "iloveyouiloveyou",
	"iloveyou12345", "trustno1trustno1", "football1234", "baseball1234", "basketball12", "basketball123",
	"superman1234", "batman123456", "starwars1234", "pokemon12345", "princess1234", "sunshine1234", "monkey123456",
	"dragon123456", "master123456", "shadow123456", "michael12345", "jennifer1234", "computer1234", "internet1234",
	"administrator", "administrator1", "admin1234567", "adminadmin123", "rootroot1234", "letmein123456",
	"correcthorsebatterystaple", "thequickbrownfox", "thequickbrownfoxjumpsoverthelazydog", "loremipsumdolor",
	"cocoparrot123", "cocoparrot1234", "cocomail1234", "cocomessenger", "coco12345678",
]);
