/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.james.jmap.method

import java.time.ZonedDateTime
import java.util.Date

import com.google.inject.multibindings.{Multibinder, ProvidesIntoSet}
import com.google.inject.{AbstractModule, Scopes}
import com.linagora.tmail.james.jmap.CheckedRefined.given
import com.linagora.tmail.james.jmap.json.EmailSendSerializer
import com.linagora.tmail.james.jmap.method.CapabilityIdentifier.LINAGORA_PGP
import com.linagora.tmail.james.jmap.model.EmailSubmissionHelper.{resolveEnvelope, senderAddresses}
import com.linagora.tmail.james.jmap.model.{EmailSendCreationId, EmailSendCreationRequest, EmailSendCreationRequestInvalidException, EmailSendCreationResponse, EmailSendRequest, EmailSendResults, EmailSetCreationFailure, EmailSetCreationResult, EmailSetCreationSuccess, EmailSubmissionCreationRequest, MimeMessageSourceImpl}
import eu.timepit.refined.auto._
import jakarta.annotation.PreDestroy
import jakarta.inject.Inject
import jakarta.mail.Flags
import jakarta.mail.internet.MimeMessage
import org.apache.james.core.{MailAddress, Username}
import org.apache.james.jmap.JMAPConfiguration
import org.apache.james.jmap.api.model.Size
import org.apache.james.jmap.core.CapabilityIdentifier.{CapabilityIdentifier, EMAIL_SUBMISSION, JMAP_CORE, JMAP_MAIL}
import org.apache.james.jmap.core.Invocation.{Arguments, MethodName}
import org.apache.james.jmap.core.SetError.SetErrorDescription
import org.apache.james.jmap.core.{Invocation, JmapRfc8621Configuration, Properties, SessionTranslator, SetError, UTCDate, UuidState}
import org.apache.james.jmap.json.EmailSetSerializer
import org.apache.james.jmap.mail.{BlobId, EmailCreationLimits, EmailCreationRequest, EmailCreationResponse, EmailSubmissionId, Envelope, RequestTooLargeException, ThreadId}
import org.apache.james.jmap.method.EmailSubmissionSetMethod.{LOGGER, validateFromHeader}
import org.apache.james.jmap.method.{EmailSetMethod, EmailSubmissionSetMethod, ForbiddenFromException, ForbiddenMailFromException, InvocationWithContext, Method, MethodRequiringAccountId, NoRecipientException, SizeExceededException}
import org.apache.james.jmap.routes.{BlobResolvers, ProcessingContext, SessionSupplier}
import org.apache.james.lifecycle.api.{LifecycleUtil, Startable}
import org.apache.james.mailbox.MessageManager.AppendCommand
import org.apache.james.mailbox.model.{MailboxId, MessageId}
import org.apache.james.mailbox.{DelegatedSendAs, MailboxManager, MailboxSession}
import org.apache.james.metrics.api.MetricFactory
import org.apache.james.mime4j.dom.Message
import org.apache.james.mime4j.message.DefaultMessageWriter
import org.apache.james.queue.api.MailQueueFactory.SPOOL
import org.apache.james.queue.api.{MailQueue, MailQueueFactory}
import org.apache.james.rrt.api.CanSendFrom
import org.apache.james.server.core.{MailImpl, MimeMessageSource, MimeMessageWrapper}
import org.apache.james.user.api.UsersRepository
import org.apache.james.util.ReactorUtils
import org.apache.james.util.html.HtmlTextExtractor
import org.apache.james.utils.{InitializationOperation, InitilizationOperationBuilder}
import org.apache.mailet.{Attribute, AttributeValue, Mail}
import org.reactivestreams.Publisher
import play.api.libs.json.{JsArray, JsError, JsLookupResult, JsObject, JsSuccess}
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.{SFlux, SMono}
import reactor.core.scheduler.Schedulers
import reactor.util.concurrent.Queues

import scala.jdk.CollectionConverters._
import scala.jdk.OptionConverters._
import scala.util.Try

class EmailSendMethodModule extends AbstractModule {
  override def configure(): Unit = {
    bind(classOf[EmailSendMethod]).in(Scopes.SINGLETON)

    Multibinder.newSetBinder(binder(), classOf[Method])
      .addBinding()
      .to(classOf[EmailSendMethod])
  }

  @ProvidesIntoSet
  def initEmailSends(instance: EmailSendMethod): InitializationOperation = {
    InitilizationOperationBuilder.forClass(classOf[EmailSendMethod])
      .init(new org.apache.james.utils.InitilizationOperationBuilder.Init() {
        override def init(): Unit = instance.init
      })
  }
}

object EmailSendMethod {
  // Refuses fields jakarta.mail and mime4j would not read alike, e.g. "From(x):" which mime4j reads as a From field,
  // or a bare CR in the header block
  def validateHeaderFields(mimeMessage: MimeMessage): SMono[MimeMessage] =
    EmailSubmissionSetMethod.validateHeaderFields(mimeMessage)
      .onErrorMap {
        case e: IllegalArgumentException => EmailSendCreationRequestInvalidException(
          SetError.invalidArguments(SetErrorDescription(e.getMessage)))
        case e => e
      }
}

class EmailSendMethod @Inject()(emailSetSerializer: EmailSetSerializer,
                                mailQueueFactory: MailQueueFactory[_ <: MailQueue],
                                canSendFrom: CanSendFrom,
                                delegatedSendAs: DelegatedSendAs,
                                usersRepository: UsersRepository,
                                blobResolvers: BlobResolvers,
                                htmlTextExtractor: HtmlTextExtractor,
                                mailboxManager: MailboxManager,
                                emailSetMethod: EmailSetMethod,
                                configuration: JMAPConfiguration,
                                jmapRfc8621Configuration: JmapRfc8621Configuration,
                                submissionValidations: SubmissionValidations,
                                val metricFactory: MetricFactory,
                                val sessionTranslator: SessionTranslator,
                                val sessionSupplier: SessionSupplier) extends MethodRequiringAccountId[EmailSendRequest] with Startable {

  override val methodName: MethodName = MethodName("Email/send")

  override val requiredCapabilities: Set[CapabilityIdentifier] = Set(JMAP_CORE, JMAP_MAIL, EMAIL_SUBMISSION, LINAGORA_PGP)

  var queue: MailQueue = _

  private val emailCreationLimits: EmailCreationLimits = EmailCreationLimits(
    maxAttachments = jmapRfc8621Configuration.maxAttachmentsPerEmail,
    maxSizeAttachments = jmapRfc8621Configuration.maxSizeAttachmentsPerEmail.asLong())

  def init: Unit = queue = mailQueueFactory.createQueue(SPOOL)

  @PreDestroy def dispose: Unit =
    Try(queue.close())
      .recover(e => LOGGER.debug("error closing queue", e))

  override def getRequest(mailboxSession: MailboxSession,
                          invocation: Invocation): Either[Exception, EmailSendRequest] =
    validateCounts(invocation.arguments.value)
      .flatMap(_ => EmailSendSerializer.deserializeEmailSendRequest(invocation.arguments.value)
        .asEitherRequest)
      .flatMap(emailSendRequest => emailSendRequest.validate)

  // Email/send is not a /set method, which James counts centrally: counted before the creations are read.
  // The creations and the emails to update or destroy once sent have the same maximum, each on their own.
  private def validateCounts(arguments: JsObject): Either[Exception, Unit] =
    for {
      _ <- validateCount(sizeOf(arguments \ "create"), "an Email/send request")
      _ <- validateCount(sizeOf(arguments \ "onSuccessUpdateEmail"), "onSuccessUpdateEmail of an Email/send request")
      _ <- validateCount(sizeOf(arguments \ "onSuccessDestroyEmail"), "onSuccessDestroyEmail of an Email/send request")
    } yield ()

  private def sizeOf(items: JsLookupResult): Int =
    items.toOption match {
      case Some(JsObject(fields)) => fields.size
      case Some(JsArray(values)) => values.size
      case _ => 0
    }

  private def validateCount(count: Int, location: String): Either[Exception, Unit] = {
    val maximum = jmapRfc8621Configuration.maxObjectsInSet.value.value
    if (count > maximum) {
      Left(RequestTooLargeException(s"Too many items in $location. Got $count items instead of maximum $maximum."))
    } else {
      Right(())
    }
  }

  override def doProcess(capabilities: Set[CapabilityIdentifier],
                         invocation: InvocationWithContext,
                         mailboxSession: MailboxSession,
                         request: EmailSendRequest): Publisher[InvocationWithContext] =
    create(request, mailboxSession, invocation.processingContext)
      .flatMapMany(createResults => {
        val explicitInvocation: InvocationWithContext = InvocationWithContext(
          invocation = Invocation(
            methodName = invocation.invocation.methodName,
            arguments = Arguments(EmailSendSerializer.serializeEmailSendResponse(
              createResults._1.asResponse(request.accountId, UuidState.INSTANCE))
              .as[JsObject]),
            methodCallId = invocation.invocation.methodCallId),
          processingContext = createResults._2)

        val emailSetCall: SMono[InvocationWithContext] = request.implicitEmailSetRequest(createResults._1.resolveMessageId)
          .fold(e => SMono.error(e),
            maybeEmailSetRequest => maybeEmailSetRequest.map(emailSetRequest => emailSetMethod.doProcess(
              capabilities = capabilities,
              invocation = invocation,
              mailboxSession = mailboxSession,
              request = emailSetRequest))
              .getOrElse(SMono.empty))

        SFlux.concat(SMono.just(explicitInvocation), emailSetCall)
      })

  private def create(request: EmailSendRequest,
                     mailboxSession: MailboxSession,
                     processingContext: ProcessingContext): SMono[(EmailSendResults, ProcessingContext)] =
    SFlux.fromIterable(request.create.view)
      .fold[SMono[(EmailSendResults, ProcessingContext)]](SMono.just(EmailSendResults.empty() -> processingContext)) {
        (acc: SMono[(EmailSendResults, ProcessingContext)], elem: (EmailSendCreationId, JsObject)) => {
          val (emailSendCreationId, jsObject) = elem
          acc.flatMap {
            case (creationResult, processingContext) =>
              createEach(emailSendCreationId, jsObject, mailboxSession, processingContext)
                .map(e => EmailSendResults.merge(creationResult, e._1) -> e._2)
          }
        }
      }
      .flatMap(any => any)
      .subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER)

  private def createEach(clientId: EmailSendCreationId,
                         jsObject: JsObject,
                         mailboxSession: MailboxSession,
                         processingContext: ProcessingContext): SMono[(EmailSendResults, ProcessingContext)] = {
    parseCreationRequest(jsObject)
      .fold(error => SMono.error(error),
        createEmailAndEmailSubmission(clientId, mailboxSession, _))
      .map(response => EmailSendResults.created(clientId, response) -> processingContext)
      .onErrorResume(error => SMono.just(EmailSendResults.notCreated(clientId, error) -> processingContext))
  }

  private def createEmailAndEmailSubmission(clientId: EmailSendCreationId,
                                            mailboxSession: MailboxSession,
                                            request: EmailSendCreationRequest): SMono[EmailSendCreationResponse] =
    createEmail(clientId, mailboxSession, request.emailCreate)
      .flatMap {
        case failure: EmailSetCreationFailure => SMono.error(failure.error)
        case success: EmailSetCreationSuccess => createEmailSubmission(
          mailboxSession,
          success.response,
          success.originalMessage,
          request.emailSubmissionSet)
      }

  private def parseCreationRequest(jsObject: JsObject): Either[EmailSendCreationRequestInvalidException, EmailSendCreationRequest] =
    EmailSendCreationRequest.validateProperties(jsObject)
      .flatMap(validJson => EmailSendSerializer.deserializeEmailSendCreationRequest(validJson) match {
        case JsSuccess(createRequest, _) => createRequest.validate()
        case JsError(errors) => Left(EmailSendCreationRequestInvalidException.parse(errors))
      })
      .flatMap(createRequestRaw => createRequestRaw.toModel(emailSetSerializer))

  def createEmail(clientId: EmailSendCreationId,
                  mailboxSession: MailboxSession,
                  request: EmailCreationRequest): SMono[EmailSetCreationResult] = {
    val mailboxIds: List[MailboxId] = request.mailboxIds.value
    if (mailboxIds.size != 1) {
      SMono.just(EmailSetCreationFailure(clientId, new IllegalArgumentException("mailboxIds need to have size 1")))
    } else {
      request.toMime4JMessage(blobResolvers, htmlTextExtractor, mailboxSession, emailCreationLimits)
        .flatMap(message => append(clientId, request, message, mailboxSession, mailboxIds))
        .onErrorResume(e => SMono.just[EmailSetCreationResult](EmailSetCreationFailure(clientId, e)))
    }
  }

  def createEmailSubmission(mailboxSession: MailboxSession,
                            emailCreationResponse: EmailCreationResponse,
                            originalMessage: Array[Byte],
                            request: EmailSubmissionCreationRequest): SMono[EmailSendCreationResponse] = {
    val emailId: MessageId = emailCreationResponse.id
    val submissionId: EmailSubmissionId = EmailSubmissionId.generate
    for {
      message <- SMono.fromTry(toMimeMessage(submissionId.value, originalMessage))
      _ <- EmailSubmissionSetMethod.discloseDelegatee(delegatedSendAs, usersRepository, mailboxSession)(message)
      envelope <- SMono.fromTry(resolveEnvelope(message, request.envelope))
      _ <- validate(mailboxSession)(message, envelope)
      mail <- SMono.fromCallable(() => {
        val mailImpl: MailImpl = MailImpl.builder()
          .name(submissionId.value.value)
          // Duplicated recipients would make RecipientRewriteTable fail and the mail be lost for everyone
          .addRecipients(envelope.rcptTo.map(_.email).distinct.asJava)
          .sender(envelope.mailFrom.email)
          .addAttribute(new Attribute(Mail.JMAP_AUTH_USER, AttributeValue.of(mailboxSession.getUser.asString())))
          .build()
        mailImpl.setMessageNoCopy(message)
        mailImpl
      })
      _ <- submissionValidations(mail, mailboxSession)
      _ <- SMono(queue.enqueueReactive(mail))
        .`then`(SMono.fromCallable(() => LifecycleUtil.dispose(mail))
          .subscribeOn(Schedulers.boundedElastic()))
        .`then`(SMono.just(submissionId))
    } yield {
      EmailSendCreationResponse(
        emailSubmissionId = submissionId,
        emailId = emailId,
        blobId = emailCreationResponse.blobId,
        threadId = emailCreationResponse.threadId,
        size = emailCreationResponse.size)
    }
  }

  def toMimeMessage(name: String, message: Array[Byte]): Try[MimeMessageWrapper] = {
    val source: MimeMessageSource = MimeMessageSourceImpl(name, message)
    Try(new MimeMessageWrapper(source))
      .recover(e => {
        LifecycleUtil.dispose(source)
        throw e
      })
  }

  private def validate(session: MailboxSession)(mimeMessage: MimeMessage, envelope: Envelope): SMono[MimeMessage] =
    EmailSendMethod.validateHeaderFields(mimeMessage)
      .flatMap(_ => validateSenderFields(session)(mimeMessage, envelope))

  // Checks the From and Sender addresses as both jakarta.mail and mime4j read them
  private def validateSenderFields(session: MailboxSession)(mimeMessage: MimeMessage, envelope: Envelope): SMono[MimeMessage] =
    SFlux.fromIterable(senderAddresses(mimeMessage))
      .filterWhen({
        // A field that does not parse cannot be allowed
        case (_, Left(_)) => SMono.just(true)
        // Upon delegation, the user who authenticated may disclose itself in Sender (RFC 5322 section 3.6.2)
        case ("sender", Right(address)) if isLoggedInUser(session, address) => SMono.just(false)
        case (_, Right(address)) => isForbiddenHeaderAddress(session, address)
      }, Queues.SMALL_BUFFER_SIZE)
      .map { case (header, address) => header -> address.merge }
      .collectSeq()
      .flatMap { forbiddenHeaders =>
        if (forbiddenHeaders.nonEmpty) {
          SMono.error(ForbiddenFromException(forbiddenHeaders.map(_._2).toList,
            Properties.toProperties(forbiddenHeaders.map(_._1).toSet)))
        } else if (envelope.rcptTo.isEmpty) {
          SMono.error(NoRecipientException())
        } else {
          isForbiddenSender(session, envelope.mailFrom.email)
            .filter(identity)
            .flatMap[MimeMessage](_ => SMono.error(ForbiddenMailFromException(envelope.mailFrom.email.asString)))
            .switchIfEmpty(SMono.just(mimeMessage))
        }
      }

  private def isLoggedInUser(session: MailboxSession, address: String): Boolean =
    session.getLoggedInUser.toScala.exists(loggedInUser => EmailSubmissionSetMethod.names(usersRepository, address, loggedInUser))

  // A header address that is not a valid mail address cannot be allowed
  private def isForbiddenHeaderAddress(session: MailboxSession, address: String): SMono[Boolean] =
    Try(new MailAddress(address))
      .fold(_ => SMono.just(true), mailAddress => isForbiddenSender(session, mailAddress))

  private def isForbiddenSender(session: MailboxSession, address: MailAddress): SMono[Boolean] =
    SMono.fromPublisher(canSendFrom.userCanSendFromReactive(session.getUser, Username.fromMailAddress(address)))
      .map(allowed => !Boolean.unbox(allowed))

  private def append(clientId: EmailSendCreationId,
                     request: EmailCreationRequest,
                     message: Message,
                     mailboxSession: MailboxSession,
                     mailboxIds: List[MailboxId]): SMono[EmailSetCreationSuccess] =
    for {
      mailbox <- SMono(mailboxManager.getMailboxReactive(mailboxIds.head, mailboxSession))
      messageAsBytes = DefaultMessageWriter.asBytes(message)
      _ <- SMono(Mono.using[MimeMessage, MimeMessageWrapper](
        () => toMimeMessage(clientId.id, messageAsBytes).get,
        (mimeMessage: MimeMessageWrapper) => validateFromHeader(mimeMessage).asJava(),
        (mimeMessage: MimeMessageWrapper) => LifecycleUtil.dispose(mimeMessage)))
      appendCommandEither = Right(AppendCommand.builder()
        .recent()
        .withFlags(request.keywords.map(_.asFlags).getOrElse(new Flags()))
        .withInternalDate(Date.from(request.receivedAt.getOrElse(UTCDate(ZonedDateTime.now())).asUTC.toInstant))
        .build(messageAsBytes))
        .flatMap(appendCommand =>
          configuration.getMaximumSendSize.toScala
            .filter(limit => appendCommand.getMsgIn.size() > limit)
            .map(limit => Left(SizeExceededException(appendCommand.getMsgIn.size(), limit)))
            .getOrElse(Right(appendCommand)))

      appendResult <- appendCommandEither.fold(SMono.error(_),
        appendCommand => SMono(mailbox.appendMessageReactive(appendCommand, mailboxSession)))
    } yield {
      val blobId: Option[BlobId] = BlobId.of(appendResult.getId.getMessageId).toOption
      val threadId: ThreadId = ThreadId.fromJava(appendResult.getThreadId)
      EmailSetCreationSuccess(clientId,
        EmailCreationResponse(appendResult.getId.getMessageId, blobId, threadId, Size.sanitizeSize(appendResult.getSize)),
        messageAsBytes)
    }
}
