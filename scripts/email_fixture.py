"""Request verification codes through the backend's isolated mail transport."""

from secrets import token_hex


EMAIL_TEST_HEADERS = {"X-Email-Test": "true"}


def fixture_email():
    return f"fixture-{token_hex(8)}@example.test"


def get_fixture_code(client, email, path="/auth/registration-code"):
    response = client.post(path, json={"email": email}, headers=EMAIL_TEST_HEADERS)
    response.raise_for_status()
    return response.json()["test_code"]


def register_fixture_user(client, username, password):
    email = fixture_email()
    response = client.post(
        "/auth/register",
        json={
            "username": username,
            "password": password,
            "email": email,
            "code": get_fixture_code(client, email),
        },
    )
    response.raise_for_status()
    return response.json()
