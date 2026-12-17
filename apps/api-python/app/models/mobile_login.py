"""Temporary phone authorizations and installation-scoped fnOS associations."""

from sqlalchemy import BigInteger, ForeignKey, Index, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base


class LoginInvitation(Base):
    __tablename__ = "LoginInvitation"
    __table_args__ = (
        Index("LoginInvitation_expires_idx", "expiresAt"),
        Index("LoginInvitation_session_idx", "sessionId"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    session_id: Mapped[str] = mapped_column(
        "sessionId", ForeignKey("Session.id", ondelete="CASCADE")
    )
    server: Mapped[str] = mapped_column(String(191))
    expires: Mapped[int] = mapped_column("expiresAt", BigInteger)
    state: Mapped[str] = mapped_column(String(16))
    chosen: Mapped[str | None] = mapped_column(String(64))
    issued: Mapped[str | None] = mapped_column(String(191))


class LoginApplication(Base):
    __tablename__ = "LoginApplication"
    __table_args__ = (
        UniqueConstraint("invitationId", "challenge"),
        UniqueConstraint("invitationId", "code"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    invitation_id: Mapped[str] = mapped_column(
        "invitationId", ForeignKey("LoginInvitation.id", ondelete="CASCADE")
    )
    device: Mapped[str] = mapped_column(Text)
    challenge: Mapped[str] = mapped_column(String(43))
    code: Mapped[str] = mapped_column(String(6))
    state: Mapped[str] = mapped_column(String(16))


class FnosBinding(Base):
    __tablename__ = "FnosBinding"
    __table_args__ = (
        UniqueConstraint("server", "installation", "uid"),
        Index("FnosBinding_user_idx", "userId"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    server: Mapped[str] = mapped_column(String(191))
    installation: Mapped[str] = mapped_column(String(64))
    uid: Mapped[str] = mapped_column(String(64))
    username: Mapped[str] = mapped_column(Text)
    user_id: Mapped[str] = mapped_column(
        "userId", ForeignKey("User.id", ondelete="CASCADE")
    )


class FnosProofUse(Base):
    __tablename__ = "FnosProofUse"
    __table_args__ = (Index("FnosProofUse_expires_idx", "expiresAt"),)
    nonce: Mapped[str] = mapped_column(String(64), primary_key=True)
    expires: Mapped[int] = mapped_column("expiresAt", BigInteger)
